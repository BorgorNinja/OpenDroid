package dev.opendroid.app.data.attachments

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import android.webkit.MimeTypeMap
import dev.opendroid.app.domain.AttachmentKind
import dev.opendroid.app.domain.AttachmentPart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Imports user-picked images/videos into private storage
 * (`filesDir/attachments/`) as [AttachmentPart]s.
 *
 * Images are transcoded to JPEG (max dimension 1568, quality 82) with a
 * <=256px thumbnail. Videos are copied as-is, with a <=512px thumbnail at
 * the midpoint and up to 6 <=1024px JPEG frames (quality 80) evenly spaced
 * between the 100ms head/tail offsets. Frame/thumbnail extraction failures
 * never invalidate an otherwise-imported part.
 */
object AttachmentStore {

    private const val MAX_INPUT_BYTES: Long = 200L * 1024L * 1024L
    private const val MAX_IMAGE_DIMENSION = 1568
    private const val MAX_IMAGE_THUMB_DIMENSION = 256
    private const val MAX_VIDEO_THUMB_DIMENSION = 512
    private const val MAX_FRAME_DIMENSION = 1024
    private const val MAX_FRAME_COUNT = 6
    private const val FRAME_EDGE_SKIP_MS = 100L
    private const val JPEG_QUALITY_IMAGE = 82
    private const val JPEG_QUALITY_FRAME = 80
    private const val COPY_BUFFER_SIZE = 8192

    suspend fun import(context: Context, uri: Uri): AttachmentPart =
        withContext(Dispatchers.IO) { importOnIo(context, uri) }

    fun imageDataUri(part: AttachmentPart): String =
        dataUri(File(part.path), part.mime.ifBlank { "image/jpeg" })

    fun frameDataUris(part: AttachmentPart): List<String> =
        part.framePaths
            .map { dataUri(File(it), "image/jpeg") }
            .filter { it.isNotEmpty() }

    fun thumbnailFile(part: AttachmentPart): File? {
        for (candidate in listOf(part.thumbnailPath, part.path)) {
            if (candidate.isBlank()) continue
            val file = File(candidate)
            if (file.isFile) return file
        }
        return null
    }

    private fun importOnIo(context: Context, uri: Uri): AttachmentPart {
        val dir = File(context.filesDir, "attachments").apply { mkdirs() }
        val (displayName, declaredSize) = resolveDisplayNameAndSize(context, uri)
        val name = displayName?.takeIf { it.isNotBlank() } ?: "attachment"
        if (declaredSize != null && declaredSize > MAX_INPUT_BYTES) {
            throw IllegalArgumentException("Attachment exceeds 200 MB limit: $name")
        }
        val mime = resolveMime(context, uri, name)
        val kind = when {
            mime?.startsWith("image/") == true -> AttachmentKind.IMAGE
            mime?.startsWith("video/") == true -> AttachmentKind.VIDEO
            else -> throw IllegalArgumentException(
                "Unsupported attachment type: ${mime ?: "unknown"}",
            )
        }
        val id = UUID.randomUUID().toString()
        return when (kind) {
            AttachmentKind.IMAGE -> importImage(context, uri, dir, id, name)
            AttachmentKind.VIDEO -> importVideo(context, uri, dir, id, name, mime.orEmpty())
        }
    }

    private fun importImage(
        context: Context,
        uri: Uri,
        dir: File,
        id: String,
        name: String,
    ): AttachmentPart {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { input ->
            BitmapFactory.decodeStream(input, null, bounds)
        } ?: throw IllegalArgumentException("Cannot open attachment: $name")
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IllegalArgumentException("Unsupported or corrupt image: $name")
        }
        val sampleSize = calculateInSampleSize(
            bounds.outWidth, bounds.outHeight, MAX_IMAGE_DIMENSION,
        )
        val decodeOptions = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val bitmap = context.contentResolver.openInputStream(uri)?.use { input ->
            BitmapFactory.decodeStream(input, null, decodeOptions)
        } ?: throw IllegalArgumentException("Unsupported or corrupt image: $name")

        val scaled = scaledBitmap(bitmap, MAX_IMAGE_DIMENSION)
        val dest = File(dir, "$id.jpg")
        try {
            writeJpeg(scaled, dest, JPEG_QUALITY_IMAGE)
            val thumbPath = writeImageThumbnail(scaled, dir, id)
            return AttachmentPart(
                id = id,
                kind = AttachmentKind.IMAGE,
                name = name,
                path = dest.absolutePath,
                mime = "image/jpeg",
                byteSize = dest.length(),
                width = scaled.width,
                height = scaled.height,
                durationMs = 0L,
                thumbnailPath = thumbPath,
                framePaths = emptyList(),
            )
        } catch (e: Exception) {
            dest.delete()
            throw e
        } finally {
            if (scaled !== bitmap) scaled.recycle()
            bitmap.recycle()
        }
    }

    private fun importVideo(
        context: Context,
        uri: Uri,
        dir: File,
        id: String,
        name: String,
        mime: String,
    ): AttachmentPart {
        val dest = File(dir, "$id${videoExtension(mime, name)}")
        copyWithCap(context, uri, dest, name)

        var durationMs = 0L
        var width = 0
        var height = 0
        var thumbnailPath = ""
        var framePaths: List<String> = emptyList()

        val retriever = MediaMetadataRetriever()
        try {
            val sourceOk = try {
                retriever.setDataSource(dest.absolutePath)
                true
            } catch (_: Exception) {
                false
            }
            if (sourceOk) {
                durationMs = retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_DURATION,
                )?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                val rawWidth = retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH,
                )?.toIntOrNull()?.coerceAtLeast(0) ?: 0
                val rawHeight = retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT,
                )?.toIntOrNull()?.coerceAtLeast(0) ?: 0
                val rotation = retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION,
                )?.toIntOrNull() ?: 0
                if (rotation == 90 || rotation == 270) {
                    width = rawHeight
                    height = rawWidth
                } else {
                    width = rawWidth
                    height = rawHeight
                }
                thumbnailPath = writeVideoThumbnail(retriever, dir, id, durationMs)
                framePaths = extractFrames(retriever, dir, id, durationMs)
            }
        } finally {
            runCatching { retriever.release() }
        }

        return AttachmentPart(
            id = id,
            kind = AttachmentKind.VIDEO,
            name = name,
            path = dest.absolutePath,
            mime = mime,
            byteSize = dest.length(),
            width = width,
            height = height,
            durationMs = durationMs,
            thumbnailPath = thumbnailPath,
            framePaths = framePaths,
        )
    }

    private fun copyWithCap(context: Context, uri: Uri, dest: File, name: String) {
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalArgumentException("Cannot open attachment: $name")
        var total = 0L
        try {
            input.use { ins ->
                dest.outputStream().use { outs ->
                    val buffer = ByteArray(COPY_BUFFER_SIZE)
                    while (true) {
                        val read = ins.read(buffer)
                        if (read == -1) break
                        total += read
                        if (total > MAX_INPUT_BYTES) {
                            throw IllegalArgumentException(
                                "Attachment exceeds 200 MB limit: $name",
                            )
                        }
                        outs.write(buffer, 0, read)
                    }
                }
            }
        } catch (e: Exception) {
            dest.delete()
            throw e
        }
    }

    private fun writeImageThumbnail(source: Bitmap, dir: File, id: String): String {
        val thumbFile = File(dir, "${id}_thumb.jpg")
        return try {
            val thumb = scaledBitmap(source, MAX_IMAGE_THUMB_DIMENSION)
            try {
                writeJpeg(thumb, thumbFile, JPEG_QUALITY_IMAGE)
                thumbFile.absolutePath
            } finally {
                if (thumb !== source) thumb.recycle()
            }
        } catch (_: Exception) {
            thumbFile.delete()
            ""
        }
    }

    private fun writeVideoThumbnail(
        retriever: MediaMetadataRetriever,
        dir: File,
        id: String,
        durationMs: Long,
    ): String {
        val timeUs = if (durationMs > 0) durationMs * 1000L / 2L else 0L
        val frame = runCatching {
            retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        }.getOrNull() ?: runCatching {
            if (timeUs != 0L) {
                retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } else {
                null
            }
        }.getOrNull() ?: return ""
        val thumbFile = File(dir, "${id}_thumb.jpg")
        try {
            val scaled = scaledBitmap(frame, MAX_VIDEO_THUMB_DIMENSION)
            try {
                writeJpeg(scaled, thumbFile, JPEG_QUALITY_IMAGE)
                return thumbFile.absolutePath
            } finally {
                if (scaled !== frame) scaled.recycle()
            }
        } catch (_: Exception) {
            thumbFile.delete()
            return ""
        } finally {
            frame.recycle()
        }
    }

    private fun extractFrames(
        retriever: MediaMetadataRetriever,
        dir: File,
        id: String,
        durationMs: Long,
    ): List<String> {
        val startMs = FRAME_EDGE_SKIP_MS
        val endMs = durationMs - FRAME_EDGE_SKIP_MS
        if (durationMs <= 0L || endMs <= startMs) return emptyList()
        val paths = mutableListOf<String>()
        for (i in 0 until MAX_FRAME_COUNT) {
            val timestampMs = startMs + (endMs - startMs) * i / (MAX_FRAME_COUNT - 1)
            val frame = runCatching {
                retriever.getFrameAtTime(
                    timestampMs * 1000L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                )
            }.getOrNull() ?: continue
            val frameFile = File(dir, "${id}_f$i.jpg")
            try {
                val scaled = scaledBitmap(frame, MAX_FRAME_DIMENSION)
                try {
                    writeJpeg(scaled, frameFile, JPEG_QUALITY_FRAME)
                    paths += frameFile.absolutePath
                } finally {
                    if (scaled !== frame) scaled.recycle()
                }
            } catch (_: Exception) {
                frameFile.delete()
            } finally {
                frame.recycle()
            }
        }
        return paths
    }

    private fun scaledBitmap(source: Bitmap, maxDimension: Int): Bitmap {
        val longest = maxOf(source.width, source.height)
        if (longest <= maxDimension || longest == 0) return source
        val scale = maxDimension.toFloat() / longest.toFloat()
        val targetWidth = (source.width * scale).roundToInt()
            .coerceIn(1, maxDimension)
        val targetHeight = (source.height * scale).roundToInt()
            .coerceIn(1, maxDimension)
        return Bitmap.createScaledBitmap(source, targetWidth, targetHeight, true)
    }

    private fun calculateInSampleSize(width: Int, height: Int, maxDimension: Int): Int {
        val longest = maxOf(width, height)
        var sampleSize = 1
        while (sampleSize <= Int.MAX_VALUE / 2 &&
            longest / (sampleSize * 2) >= maxDimension
        ) {
            sampleSize *= 2
        }
        return sampleSize
    }

    private fun writeJpeg(bitmap: Bitmap, dest: File, quality: Int) {
        dest.outputStream().use { out ->
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)) {
                throw IOException("Failed to encode JPEG: ${dest.name}")
            }
        }
    }

    private fun dataUri(file: File, mime: String): String {
        if (!file.isFile) return ""
        val bytes = try {
            file.readBytes()
        } catch (_: Exception) {
            return ""
        }
        if (bytes.isEmpty()) return ""
        val type = mime.ifBlank { "image/jpeg" }
        return "data:$type;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    private fun resolveMime(context: Context, uri: Uri, name: String): String? {
        val declared = runCatching { context.contentResolver.getType(uri) }
            .getOrNull()
            ?.substringBefore(';')
            ?.trim()
            ?.lowercase()
            ?.takeIf { it.isNotBlank() }
        return declared ?: inferredMimeFromName(name)
    }

    private fun inferredMimeFromName(name: String): String? {
        if (!name.contains('.')) return null
        val extension = name.substringAfterLast('.')
            .lowercase()
            .filter { it.isLetterOrDigit() }
            .takeIf { it.isNotEmpty() }
            ?: return null
        return runCatching {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
        }.getOrNull()?.lowercase()?.takeIf { it.isNotBlank() }
    }

    private fun videoExtension(mime: String, name: String): String {
        val fromMime = runCatching {
            MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
        }.getOrNull()
            ?.lowercase()
            ?.filter { it.isLetterOrDigit() }
            ?.takeIf { it.isNotEmpty() }
        if (fromMime != null) return ".$fromMime"
        if (name.contains('.')) {
            val fromName = name.substringAfterLast('.')
                .lowercase()
                .filter { it.isLetterOrDigit() }
                .takeIf { it.isNotEmpty() && it.length <= 5 }
            if (fromName != null) return ".$fromName"
        }
        return ".mp4"
    }

    private fun resolveDisplayNameAndSize(
        context: Context,
        uri: Uri,
    ): Pair<String?, Long?> {
        return try {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (!cursor.moveToFirst()) {
                    null to null
                } else {
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val name = if (nameIndex >= 0 && !cursor.isNull(nameIndex)) {
                        cursor.getString(nameIndex)
                    } else {
                        null
                    }
                    val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                    val size = if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                        cursor.getLong(sizeIndex).takeIf { it >= 0L }
                    } else {
                        null
                    }
                    name to size
                }
            } ?: (null to null)
        } catch (_: Exception) {
            null to null
        }
    }
}

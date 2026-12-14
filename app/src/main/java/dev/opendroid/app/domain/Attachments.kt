package dev.opendroid.app.domain

enum class AttachmentKind { IMAGE, VIDEO }

data class AttachmentPart(
    override val id: String,
    val kind: AttachmentKind,
    val name: String,
    val path: String,
    val mime: String,
    val byteSize: Long = 0,
    val width: Int = 0,
    val height: Int = 0,
    val durationMs: Long = 0,
    val thumbnailPath: String = "",
    val framePaths: List<String> = emptyList(),
) : Part

package dev.opendroid.app.data.tools

import android.content.Context
import java.io.File
import java.io.IOException

object Workspace {
    fun dir(context: Context): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        return File(base, "workspace").apply { mkdirs() }
    }

    fun resolveInWorkspace(root: File, path: String): File? {
        val rootCanonical = try {
            root.canonicalFile
        } catch (e: IOException) {
            return null
        }
        if (path.isEmpty()) return rootCanonical
        val raw = if (File(path).isAbsolute) File(path) else File(rootCanonical, path)
        val candidate = try {
            raw.canonicalFile
        } catch (e: IOException) {
            return null
        }
        val rootPath = rootCanonical.path
        val prefix = if (rootPath.endsWith(File.separator)) rootPath else rootPath + File.separator
        return if (candidate.path == rootPath || candidate.path.startsWith(prefix)) candidate else null
    }
}

package me.timschneeberger.rootlessjamesdsp.utils.storage

import java.io.File
import java.io.IOException

internal object SafeFilePaths {
    @Throws(IOException::class)
    fun archiveEntry(root: File, entryName: String): File? {
        if (entryName.isBlank() || File(entryName).isAbsolute) {
            return null
        }

        val targetRoot = root.canonicalFile
        val destination = File(targetRoot, entryName).canonicalFile
        return destination.takeIf { it.isWithin(targetRoot) && it != targetRoot }
    }

    @Throws(IOException::class)
    fun directChild(root: File, displayName: String): File? {
        if (displayName.isBlank() || displayName == "." || displayName == "..") {
            return null
        }

        val targetRoot = root.canonicalFile
        val destination = File(targetRoot, displayName).canonicalFile
        return destination.takeIf { it.parentFile == targetRoot }
    }

    private fun File.isWithin(root: File): Boolean {
        return path.startsWith(root.path + File.separator)
    }
}

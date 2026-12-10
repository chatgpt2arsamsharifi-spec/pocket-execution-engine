package com.pocketexecutionengine.app

import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipInputStream

data class WorkspaceImportResult(val fileCount: Int, val uncompressedBytes: Long)

/**
 * Validates and extracts a ZIP into a staging directory before replacing the workspace.
 * Limits apply to expanded data, not just the compressed archive size.
 */
object WorkspaceArchiveImporter {
    private const val DEFAULT_MAX_FILES = 1_000
    private const val DEFAULT_MAX_BYTES = 50L * 1024L * 1024L

    fun importZip(
        archive: File,
        workspaceRoot: File,
        maxFiles: Int = DEFAULT_MAX_FILES,
        maxUncompressedBytes: Long = DEFAULT_MAX_BYTES
    ): WorkspaceImportResult {
        require(maxFiles > 0) { "maxFiles must be positive" }
        require(maxUncompressedBytes > 0) { "maxUncompressedBytes must be positive" }
        val zipFile = archive.canonicalFile
        require(zipFile.isFile) { "Archive must be an existing file" }
        val root = workspaceRoot.absoluteFile.canonicalFile
        require(!isWithin(zipFile, root)) { "Archive must be outside the workspace" }
        val parent = root.parentFile ?: throw IllegalArgumentException("Workspace has no parent directory")
        if (!parent.exists() && !parent.mkdirs()) error("Could not create workspace parent")

        val staging = createTempDirectory(parent, "pee-import-")
        var backup: File? = null
        var fileCount = 0
        var totalBytes = 0L
        try {
            val kinds = HashMap<String, Boolean>()
            ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zip ->
                var entryCount = 0
                while (true) {
                    val entry = zip.nextEntry ?: break
                    entryCount += 1
                    require(entryCount <= maxFiles * 2 + 100) { "Archive contains too many entries" }
                    val normalized = normalizeEntry(entry.name)
                    val isDirectory = entry.isDirectory || entry.name.endsWith("/")
                    require(!kinds.containsKey(normalized)) { "Archive contains duplicate path: $normalized" }
                    var ancestor = normalized.substringBeforeLast('/', "")
                    while (ancestor.isNotEmpty()) {
                        require(kinds[ancestor] != false) { "Archive path conflicts with file: $ancestor" }
                        ancestor = ancestor.substringBeforeLast('/', "")
                    }
                    if (!isDirectory) {
                        require(kinds.keys.none { it.startsWith("$normalized/") }) {
                            "Archive file conflicts with an existing child path: $normalized"
                        }
                    }
                    if (!isDirectory) {
                        require(fileCount < maxFiles) { "Archive exceeds the $maxFiles-file limit" }
                        fileCount += 1
                    }
                    kinds[normalized] = isDirectory
                    val target = File(staging, normalized).canonicalFile
                    require(isWithin(target, staging.canonicalFile)) { "Archive entry escapes staging directory" }
                    if (isDirectory) {
                        if (!target.exists() && !target.mkdirs()) error("Could not create directory: $normalized")
                    } else {
                        val targetParent = target.parentFile ?: error("Invalid archive entry: $normalized")
                        if (!targetParent.exists() && !targetParent.mkdirs()) error("Could not create directory for: $normalized")
                        FileOutputStream(target).use { output ->
                            val buffer = ByteArray(32 * 1024)
                            while (true) {
                                val count = zip.read(buffer)
                                if (count < 0) break
                                totalBytes += count
                                require(totalBytes <= maxUncompressedBytes) {
                                    "Archive exceeds the $maxUncompressedBytes-byte expanded-size limit"
                                }
                                output.write(buffer, 0, count)
                            }
                        }
                    }
                    zip.closeEntry()
                }
            }

            if (root.exists()) {
                backup = createTempDirectory(parent, "pee-backup-").also { it.delete() }
                require(root.renameTo(backup)) { "Could not move existing workspace to backup" }
            }
            if (!staging.renameTo(root)) {
                backup?.renameTo(root)
                error("Could not activate imported workspace")
            }
            backup?.deleteRecursively()
            backup = null
            return WorkspaceImportResult(fileCount, totalBytes)
        } finally {
            staging.deleteRecursively()
            backup?.let {
                if (!root.exists()) it.renameTo(root) else it.deleteRecursively()
            }
        }
    }

    private fun normalizeEntry(raw: String): String {
        require(raw.isNotBlank()) { "Archive contains an empty path" }
        require(!raw.startsWith("/") && !raw.startsWith("\\\\")) { "Absolute archive paths are not allowed" }
        require('\\' !in raw && '\u0000' !in raw && ':' !in raw) { "Invalid archive path: $raw" }
        val trimmed = raw.removeSuffix("/")
        val parts = trimmed.split('/')
        require(parts.isNotEmpty() && parts.all { it.isNotBlank() && it != "." && it != ".." }) {
            "Invalid archive path: $raw"
        }
        return parts.joinToString("/")
    }

    private fun createTempDirectory(parent: File, prefix: String): File {
        val temp = File.createTempFile(prefix, ".tmp", parent)
        if (!temp.delete() || !temp.mkdir()) error("Could not create temporary directory")
        return temp
    }

    private fun isWithin(candidate: File, root: File): Boolean =
        candidate.path == root.path || candidate.path.startsWith(root.path + File.separator)
}

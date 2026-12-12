package com.pocketexecutionengine.app

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class WorkspaceArchiveResult(
    val archive: File,
    val fileCount: Int,
    val uncompressedBytes: Long,
    val archiveBytes: Long
)

/**
 * Builds a bounded source archive for a workspace.
 *
 * This is a convenience filter, not a security scanner. Review project contents before
 * uploading them to a remote worker.
 */
object WorkspaceArchiveExporter {
    private const val DEFAULT_MAX_FILES = 1_000
    private const val DEFAULT_MAX_BYTES = 50L * 1024L * 1024L
    private val excludedDirectories = setOf(
        ".git", ".gradle", ".idea", ".kotlin", ".svn", "build",
        "node_modules", ".venv", "venv", "__pycache__"
    )
    private val excludedNames = setOf(
        "local.properties", "google-services.json", "credentials.json",
        "id_rsa", "id_ed25519"
    )

    fun export(
        workspaceRoot: File,
        destination: File,
        maxFiles: Int = DEFAULT_MAX_FILES,
        maxUncompressedBytes: Long = DEFAULT_MAX_BYTES
    ): WorkspaceArchiveResult {
        require(maxFiles > 0) { "maxFiles must be positive" }
        require(maxUncompressedBytes > 0) { "maxUncompressedBytes must be positive" }

        val root = workspaceRoot.canonicalFile
        require(root.isDirectory) { "Workspace root must be an existing directory" }
        val output = destination.absoluteFile.canonicalFile
        require(!isWithin(output, root)) { "Archive destination must be outside the workspace" }

        val parent = output.parentFile
            ?: throw IllegalArgumentException("Archive destination has no parent directory")
        if (!parent.exists() && !parent.mkdirs()) {
            throw IllegalStateException("Could not create archive destination directory")
        }

        val files = ArrayList<Pair<File, String>>()
        collectFiles(root, root, HashSet(), files)
        require(files.size <= maxFiles) { "Workspace contains more than the $maxFiles file limit" }

        var expectedBytes = 0L
        files.forEach { (file, _) ->
            expectedBytes += file.length()
            require(expectedBytes <= maxUncompressedBytes) {
                "Workspace exceeds the $maxUncompressedBytes-byte archive limit"
            }
        }

        var writtenBytes = 0L
        var writtenFiles = 0
        try {
            ZipOutputStream(BufferedOutputStream(FileOutputStream(output))).use { zip ->
                files.forEach { (file, relativePath) ->
                    zip.putNextEntry(ZipEntry(relativePath))
                    BufferedInputStream(FileInputStream(file)).use { input ->
                        val buffer = ByteArray(32 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            writtenBytes += count
                            require(writtenBytes <= maxUncompressedBytes) {
                                "Workspace changed during export and exceeded the size limit"
                            }
                            zip.write(buffer, 0, count)
                        }
                    }
                    zip.closeEntry()
                    writtenFiles += 1
                }
            }
        } catch (error: Exception) {
            output.delete()
            throw error
        }

        return WorkspaceArchiveResult(output, writtenFiles, writtenBytes, output.length())
    }

    private fun collectFiles(
        root: File,
        current: File,
        visited: MutableSet<String>,
        result: MutableList<Pair<File, String>>
    ) {
        val canonical = current.canonicalFile
        if (!isWithin(canonical, root) || !visited.add(canonical.path)) return
        val children = canonical.listFiles()
            ?: throw IllegalStateException("Could not read workspace directory: ${canonical.path}")

        children.sortedBy { it.name }.forEach { child ->
            if (shouldExclude(child.name, child.isDirectory)) return@forEach
            val resolved = child.canonicalFile
            if (!isWithin(resolved, root)) return@forEach
            if (resolved.isDirectory) {
                collectFiles(root, resolved, visited, result)
            } else if (resolved.isFile) {
                val relative = resolved.path.removePrefix(root.path)
                    .trimStart(File.separatorChar)
                    .replace(File.separatorChar, '/')
                if (relative.isNotBlank()) result += resolved to relative
            }
        }
    }

    private fun shouldExclude(name: String, isDirectory: Boolean): Boolean {
        if (isDirectory) return name in excludedDirectories
        val lower = name.lowercase()
        if (name in excludedNames || lower == ".env" || lower.startsWith(".env.")) return true
        if (lower.startsWith("secrets.") || lower.startsWith("credentials.")) return true
        return listOf(".keystore", ".jks", ".p12", ".pfx", ".pem", ".key")
            .any(lower::endsWith)
    }

    private fun isWithin(candidate: File, root: File): Boolean =
        candidate.path == root.path || candidate.path.startsWith(root.path + File.separator)
}

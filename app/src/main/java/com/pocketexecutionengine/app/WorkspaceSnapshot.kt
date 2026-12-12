package com.pocketexecutionengine.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

data class WorkspaceFileRecord(val relativePath: String, val sizeBytes: Long, val sha256: String)

data class WorkspaceSnapshot(val files: Map<String, WorkspaceFileRecord>) {
    fun changesFrom(before: WorkspaceSnapshot): JSONArray {
        val changes = JSONArray()
        (files.keys + before.files.keys).toSortedSet().forEach { path ->
            val old = before.files[path]
            val current = files[path]
            if (old?.sha256 != current?.sha256) {
                changes.put(JSONObject()
                    .put("path", path)
                    .put("change", when {
                        old == null -> "added"
                        current == null -> "deleted"
                        else -> "modified"
                    })
                    .put("size_bytes", current?.sizeBytes ?: 0L)
                    .put("sha256", current?.sha256 ?: JSONObject.NULL))
            }
        }
        return changes
    }

    companion object {
        const val MAX_FILES = 2000
        const val MAX_SCANNED_BYTES = 25L * 1024L * 1024L
        const val MAX_DIRECTORY_ENTRIES = 5000
        const val MAX_SCANNED_ENTRIES = 10000
        const val MAX_DIRECTORY_DEPTH = 32
        private val EXCLUDED_DIRECTORIES = setOf(".git", ".gradle", ".idea", ".kotlin", ".svn", "build", "build-artifacts", "node_modules", ".venv", "venv", "__pycache__", ".ssh", "secrets", "credentials", "private", "certs")
        private val EXCLUDED_NAMES = setOf("local.properties", "google-services.json", "credentials.json", "id_rsa", "id_ed25519", ".env", ".npmrc", ".pypirc", ".netrc", "known_hosts", "authorized_keys")
        private val EXCLUDED_SUFFIXES = listOf(".keystore", ".jks", ".p12", ".pfx", ".pem", ".key", ".token", ".secret", ".crt", ".der")

        fun capture(root: File): WorkspaceSnapshot {
            require(root.exists() && root.isDirectory) { "PEE workspace is unavailable" }
            val canonicalRoot = root.canonicalFile
            val files = linkedMapOf<String, WorkspaceFileRecord>()
            var scannedBytes = 0L
            var scannedEntries = 0L

            fun visit(directory: File, relativeDirectory: String, depth: Int) {
                require(depth <= MAX_DIRECTORY_DEPTH) {
                    "Workspace snapshot exceeds the maximum directory depth of $MAX_DIRECTORY_DEPTH"
                }
                val children = directory.listFiles() ?: throw IllegalStateException("Cannot list workspace directory: $relativeDirectory")
                require(children.size <= MAX_DIRECTORY_ENTRIES) {
                    "Workspace directory exceeds the $MAX_DIRECTORY_ENTRIES entry snapshot limit"
                }
                scannedEntries += children.size.toLong()
                require(scannedEntries <= MAX_SCANNED_ENTRIES) {
                    "Workspace snapshot exceeds the $MAX_SCANNED_ENTRIES scanned-entry limit"
                }
                children.sortedBy { it.name }.forEach { child ->
                    if (child.isSymbolicLink(canonicalRoot)) return@forEach
                    if (child.isDirectory) {
                        if (child.name.lowercase() !in EXCLUDED_DIRECTORIES) {
                            val relative = if (relativeDirectory.isEmpty()) child.name else "${relativeDirectory}/${child.name}"
                            visit(child, relative, depth + 1)
                        }
                        return@forEach
                    }
                    if (!child.isFile || isSensitiveName(child.name)) return@forEach
                    val relative = if (relativeDirectory.isEmpty()) child.name else "${relativeDirectory}/${child.name}"
                    require(files.size < MAX_FILES) { "Workspace snapshot exceeds $MAX_FILES files" }
                    val remainingBudget = MAX_SCANNED_BYTES - scannedBytes
                    val (actualSize, digest) = child.sha256(remainingBudget)
                    scannedBytes += actualSize
                    files[relative] = WorkspaceFileRecord(relative, actualSize, digest)
                }
            }

            visit(canonicalRoot, "", 0)
            return WorkspaceSnapshot(files)
        }

        fun readForUpload(root: File, relativePath: String, maxBytes: Int): ByteArray {
            validateRelativePath(relativePath)
            val canonicalRoot = root.canonicalFile
            val target = File(canonicalRoot, relativePath)
            require(target.isFile && !target.isSymbolicLink(canonicalRoot)) { "Output file is missing or is a symbolic link" }
            val canonical = target.canonicalFile
            require(canonical.path.startsWith(canonicalRoot.path + File.separator)) { "Output path escapes the PEE workspace" }
            require(!isSensitiveName(target.name)) { "Sensitive-looking output filename is not eligible" }
            require(target.length() in 1..maxBytes.toLong()) { "Output file is empty or exceeds the upload limit" }
            return FileInputStream(target).use { input ->
                val output = java.io.ByteArrayOutputStream(minOf(maxBytes, target.length().toInt()))
                val buffer = ByteArray(8192)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(total + count <= maxBytes) { "Output file exceeds the upload limit" }
                    output.write(buffer, 0, count)
                    total += count
                }
                output.toByteArray()
            }
        }

        fun validateRelativePath(path: String) {
            require(path.isNotBlank() && path.length <= 240) { "Invalid output path" }
            require(!path.startsWith("/") && !path.contains('\\')) { "Output path must be workspace-relative" }
            val segments = path.split('/')
            require(segments.all { it.isNotBlank() && it != "." && it != ".." && it.matches(Regex("[A-Za-z0-9._-]{1,100}")) }) {
                "Output path contains an unsupported segment"
            }
            require(segments.none { it.lowercase() in EXCLUDED_DIRECTORIES || isSensitiveName(it) }) {
                "Output path targets an excluded directory or sensitive-looking file"
            }
        }

        private fun isSensitiveName(name: String): Boolean {
            val lower = name.lowercase()
            return lower in EXCLUDED_NAMES || lower == ".env" || lower.startsWith(".env.") ||
                lower.startsWith("secrets.") || lower.startsWith("credentials.") ||
                EXCLUDED_SUFFIXES.any(lower::endsWith)
        }

        private fun File.isSymbolicLink(root: File): Boolean = try {
            canonicalFile != absoluteFile ||
                (!canonicalFile.path.startsWith(root.path + File.separator) && canonicalFile != root)
        } catch (_: Exception) { true }

        private fun File.sha256(maxBytes: Long): Pair<Long, String> {
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            FileInputStream(this).use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(total + count <= maxBytes) { "Workspace snapshot exceeds the 25 MiB scan limit" }
                    digest.update(buffer, 0, count)
                    total += count
                }
            }
            return total to digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}

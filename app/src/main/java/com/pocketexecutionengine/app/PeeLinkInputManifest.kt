package com.pocketexecutionengine.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale

data class PeeLinkInputFile(
    val path: String,
    val sizeBytes: Int,
    val sha256: String
)

/**
 * Strict parser and bounded materializer for files referenced by a PEE Link Task.
 *
 * Remote paths are deliberately not accepted from the manifest. The queue
 * adapter derives bridge/v1/inputs/{task_id}/{path}, keeping every download
 * inside the Task's own input namespace.
 */
object PeeLinkInputManifest {
    const val MAX_FILES = 10
    const val MAX_FILE_BYTES = 1024 * 1024
    const val MAX_TOTAL_BYTES = 5 * 1024 * 1024
    const val MAX_MATERIALIZATION_MILLIS = 60_000L

    fun parse(json: JSONObject): List<PeeLinkInputFile> {
        require(json.keys().asSequence().all { it == "files" }) {
            "Input manifest contains unsupported fields"
        }
        val files = if (json.has("files")) {
            json.optJSONArray("files")
                ?: throw IllegalArgumentException("Input manifest files must be an array")
        } else JSONArray()
        require(files.length() <= MAX_FILES) {
            "Input manifest exceeds the $MAX_FILES file limit"
        }
        val result = mutableListOf<PeeLinkInputFile>()
        val seenPaths = mutableSetOf<String>()
        var totalBytes = 0L
        for (index in 0 until files.length()) {
            val item = files.optJSONObject(index)
                ?: throw IllegalArgumentException("Input manifest file $index is not an object")
            require(item.keys().asSequence().all { it in setOf("path", "size_bytes", "sha256") }) {
                "Input manifest file $index contains unsupported fields"
            }
            val path = item.optString("path")
            WorkspaceSnapshot.validateRelativePath(path)
            require(path.count { it == '/' } <= WorkspaceSnapshot.MAX_DIRECTORY_DEPTH) {
                "Input path exceeds the workspace directory depth limit"
            }
            require(seenPaths.add(path.lowercase(Locale.ROOT))) {
                "Input manifest contains duplicate or case-colliding paths"
            }
            val rawSize = item.opt("size_bytes")
            require(rawSize is Number) { "Input manifest size_bytes must be an integer" }
            val sizeNumber = rawSize.toDouble()
            require(sizeNumber.isFinite() && sizeNumber == sizeNumber.toLong().toDouble()) {
                "Input manifest size_bytes must be an integer"
            }
            val size = sizeNumber.toLong()
            require(size in 1..MAX_FILE_BYTES.toLong()) {
                "Input manifest file exceeds the $MAX_FILE_BYTES byte limit or is empty"
            }
            totalBytes += size
            require(totalBytes <= MAX_TOTAL_BYTES) {
                "Input manifest exceeds the $MAX_TOTAL_BYTES byte total"
            }
            val digest = item.optString("sha256")
            require(digest.matches(Regex("[a-f0-9]{64}"))) {
                "Input manifest SHA-256 must be 64 lowercase hexadecimal characters"
            }
            result += PeeLinkInputFile(path, size.toInt(), digest)
        }
        return result
    }
}

class PeeLinkInputCancelledException : IllegalStateException("Owner requested Task cancellation")

class PeeLinkInputTransportException(val original: Exception) :
    IllegalStateException("Task input transport failed", original)

/**
 * Downloads all inputs into memory, verifies the complete manifest, then
 * creates new workspace files without overwriting existing files. If any
 * commit step fails, files and directories created by this invocation are
 * rolled back. Existing workspace content is never modified.
 */
object PeeLinkInputMaterializer {
    fun materialize(
        workspace: File,
        taskId: String,
        files: List<PeeLinkInputFile>,
        download: (relativePath: String, maxBytes: Int) -> ByteArray,
        cancellationRequested: () -> Boolean = { false },
        timeBudgetMillis: Long = PeeLinkInputManifest.MAX_MATERIALIZATION_MILLIS
    ): JSONArray {
        require(taskId.matches(Regex("[A-Za-z0-9._:-]{8,128}"))) { "Invalid input Task ID" }
        require(timeBudgetMillis in 1L..PeeLinkInputManifest.MAX_MATERIALIZATION_MILLIS) {
            "Input materialization time budget is invalid"
        }
        if (files.isEmpty()) return JSONArray()
        require(files.size <= PeeLinkInputManifest.MAX_FILES) { "Too many input files" }
        val startedNanos = System.nanoTime()
        val budgetNanos = timeBudgetMillis * 1_000_000L
        fun checkBoundary() {
            val cancelled = try {
                cancellationRequested()
            } catch (error: Exception) {
                if (error is GitHubApiException || error is IOException) {
                    throw PeeLinkInputTransportException(error)
                }
                throw error
            }
            if (cancelled) throw PeeLinkInputCancelledException()
            if (System.nanoTime() - startedNanos >= budgetNanos) {
                throw IllegalStateException("Input materialization exceeded its time budget")
            }
        }

        val requestedRoot = workspace.absoluteFile
        val root = workspace.canonicalFile
        require(root == requestedRoot) { "PEE workspace root must not be a symbolic link" }
        if (!root.exists()) require(root.mkdirs()) { "Could not create PEE workspace" }
        require(root.isDirectory) { "PEE workspace is not a directory" }
        val validated = mutableListOf<Pair<PeeLinkInputFile, ByteArray>>()
        var totalBytes = 0L
        val uniquePaths = mutableSetOf<String>()
        for (entry in files) {
            checkBoundary()
            WorkspaceSnapshot.validateRelativePath(entry.path)
            require(entry.path.count { it == '/' } <= WorkspaceSnapshot.MAX_DIRECTORY_DEPTH) {
                "Input path exceeds the workspace directory depth limit"
            }
            require(uniquePaths.add(entry.path.lowercase(Locale.ROOT))) {
                "Input manifest contains duplicate paths"
            }
            require(entry.sizeBytes in 1..PeeLinkInputManifest.MAX_FILE_BYTES) {
                "Input file size is outside the permitted range"
            }
            totalBytes += entry.sizeBytes.toLong()
            require(totalBytes <= PeeLinkInputManifest.MAX_TOTAL_BYTES) {
                "Input manifest exceeds the total byte limit"
            }
            require(entry.sha256.matches(Regex("[a-f0-9]{64}"))) { "Invalid input SHA-256" }
            val bytes = try {
                download(entry.path, entry.sizeBytes)
            } catch (error: Exception) {
                if (error is GitHubApiException || error is IOException) {
                    throw PeeLinkInputTransportException(error)
                }
                throw error
            }
            checkBoundary()
            require(bytes.size == entry.sizeBytes) {
                "Input file size does not match the manifest: ${entry.path}"
            }
            val digest = sha256(bytes)
            require(digest == entry.sha256) {
                "Input file SHA-256 does not match the manifest: ${entry.path}"
            }
            validated += entry to bytes
        }

        val createdFiles = mutableListOf<File>()
        val createdDirectories = mutableListOf<File>()
        try {
            for ((entry, bytes) in validated) {
                checkBoundary()
                val segments = entry.path.split('/')
                var parent = root
                for (segment in segments.dropLast(1)) {
                    val child = File(parent, segment)
                    val canonicalChild = child.canonicalFile
                    require(canonicalChild == child.absoluteFile &&
                        canonicalChild.path.startsWith(root.path + File.separator)) {
                        "Input path traverses a symbolic link or escapes the workspace"
                    }
                    if (child.exists()) {
                        require(child.isDirectory) { "Input parent path is not a directory" }
                    } else {
                        require(child.mkdir()) { "Could not create input directory" }
                        createdDirectories += child
                    }
                    parent = child
                }
                val target = File(parent, segments.last())
                require(target.canonicalFile == target.absoluteFile &&
                    target.canonicalFile.path.startsWith(root.path + File.separator)) {
                    "Input target traverses a symbolic link or escapes the workspace"
                }
                if (target.exists()) {
                    require(target.isFile) { "Input target already exists and is not a regular file: ${entry.path}" }
                    val (existingSize, existingDigest) = digestFile(target, entry.sizeBytes)
                    require(existingSize == entry.sizeBytes.toLong() && existingDigest == entry.sha256) {
                        "Input target already exists with different content; overwrite is not permitted: ${entry.path}"
                    }
                    // A previous interrupted attempt may already have committed this exact input.
                    // Accept it without modifying the existing file.
                    checkBoundary()
                    continue
                }
                require(target.createNewFile()) {
                    "Input target was created concurrently; overwrite is not permitted: ${entry.path}"
                }
                createdFiles += target
                FileOutputStream(target).use { output -> output.write(bytes) }
                checkBoundary()
            }
        } catch (error: Exception) {
            createdFiles.asReversed().forEach { runCatching { it.delete() } }
            createdDirectories.asReversed().forEach { directory ->
                runCatching {
                    if (directory.isDirectory && directory.list()?.isEmpty() == true) directory.delete()
                }
            }
            throw error
        }

        val manifest = JSONArray()
        validated.forEach { (entry, _) ->
            manifest.put(JSONObject()
                .put("path", entry.path)
                .put("size_bytes", entry.sizeBytes)
                .put("sha256", entry.sha256))
        }
        return manifest
    }

    private fun digestFile(file: File, maxBytes: Int): Pair<Long, String> {
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count.toLong()
                require(total <= maxBytes.toLong()) { "Existing input target exceeds its manifest size" }
                digest.update(buffer, 0, count)
            }
        }
        return total to digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
}

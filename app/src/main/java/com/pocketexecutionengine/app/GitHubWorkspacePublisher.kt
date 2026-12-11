package com.pocketexecutionengine.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder

data class GitHubWorkspacePublishResult(
    val repository: String,
    val branch: String,
    val commitSha: String,
    val fileCount: Int,
    val totalBytes: Long
)

/**
 * Publishes a bounded snapshot of the PEE workspace using Git Database APIs.
 *
 * Existing repository files are preserved through base_tree. This publisher
 * only adds/updates eligible workspace files; it never deletes remote files.
 * Filename exclusions are convenience filters, not a secret scanner.
 */
class GitHubWorkspacePublisher(
    private val tokenProvider: () -> String,
    private val transport: GitHubHttpTransport = UrlConnectionGitHubTransport(tokenProvider),
    private val maxFiles: Int = 300,
    private val maxFileBytes: Long = 5L * 1024L * 1024L,
    private val maxTotalBytes: Long = 20L * 1024L * 1024L
) {
    fun publish(
        workspaceRoot: File,
        repository: String,
        branch: String,
        commitMessage: String = "PEE: sync workspace"
    ): GitHubWorkspacePublishResult {
        validateRepository(repository)
        require(branch.isNotBlank() && branch.length <= 255 && !branch.startsWith("-")) {
            "Invalid target branch"
        }
        require(commitMessage.isNotBlank() && commitMessage.length <= 200) {
            "Commit message must contain 1..200 characters"
        }
        require(maxFiles in 1..1000 && maxFileBytes > 0 && maxTotalBytes > 0) {
            "Invalid workspace upload limits"
        }

        val root = workspaceRoot.canonicalFile
        require(root.isDirectory) { "Workspace root does not exist" }
        val files = collectFiles(root)
        require(files.isNotEmpty()) { "Workspace has no eligible files to publish" }
        require(files.size <= maxFiles) { "Workspace exceeds the $maxFiles-file upload limit" }

        val totalBytes = files.sumOf { it.length() }
        require(totalBytes <= maxTotalBytes) {
            "Workspace exceeds the $maxTotalBytes-byte upload limit"
        }

        val baseRef = request(
            "GET",
            "/repos/$repository/git/ref/heads/${urlEncode(branch)}"
        )
        val baseCommitSha = JSONObject(baseRef).getJSONObject("object").getString("sha")
        require(baseCommitSha.matches(Regex("[a-fA-F0-9]{40}"))) {
            "GitHub returned an invalid branch commit"
        }

        val baseCommit = request("GET", "/repos/$repository/git/commits/$baseCommitSha")
        val baseTreeSha = JSONObject(baseCommit).getJSONObject("tree").getString("sha")
        require(baseTreeSha.matches(Regex("[a-fA-F0-9]{40}"))) {
            "GitHub returned an invalid base tree"
        }

        val entries = JSONArray()
        var publishedBytes = 0L
        for (file in files) {
            val relativePath = file.absolutePath.substring(root.absolutePath.length + 1)
                .replace(File.separatorChar, '/')
            validateRelativePath(relativePath)
            val bytes = file.readBytes()
            require(bytes.size.toLong() <= maxFileBytes) {
                "File exceeds per-file upload limit: $relativePath"
            }
            publishedBytes += bytes.size.toLong()
            require(publishedBytes <= maxTotalBytes) {
                "Workspace exceeds the $maxTotalBytes-byte upload limit while reading files"
            }
            val blobPayload = JSONObject()
                .put("content", encodeBase64(bytes))
                .put("encoding", "base64")
            val blobResponse = request("POST", "/repos/$repository/git/blobs", blobPayload.toString())
            val blobSha = JSONObject(blobResponse).getString("sha")
            require(blobSha.matches(Regex("[a-fA-F0-9]{40}"))) {
                "GitHub returned an invalid blob identifier"
            }
            entries.put(
                JSONObject()
                    .put("path", relativePath)
                    .put("mode", "100644")
                    .put("type", "blob")
                    .put("sha", blobSha)
            )
        }

        val treePayload = JSONObject()
            .put("base_tree", baseTreeSha)
            .put("tree", entries)
        val treeResponse = request("POST", "/repos/$repository/git/trees", treePayload.toString())
        val treeSha = JSONObject(treeResponse).getString("sha")
        require(treeSha.matches(Regex("[a-fA-F0-9]{40}"))) {
            "GitHub returned an invalid tree identifier"
        }

        val parents = JSONArray().put(baseCommitSha)
        val commitPayload = JSONObject()
            .put("message", commitMessage)
            .put("tree", treeSha)
            .put("parents", parents)
        val commitResponse = request(
            "POST",
            "/repos/$repository/git/commits",
            commitPayload.toString()
        )
        val commitSha = JSONObject(commitResponse).getString("sha")
        require(commitSha.matches(Regex("[a-fA-F0-9]{40}"))) {
            "GitHub returned an invalid commit identifier"
        }

        val updatePayload = JSONObject()
            .put("sha", commitSha)
            .put("force", false)
        request(
            "PATCH",
            "/repos/$repository/git/refs/heads/${urlEncode(branch)}",
            updatePayload.toString()
        )

        return GitHubWorkspacePublishResult(
            repository = repository,
            branch = branch,
            commitSha = commitSha,
            fileCount = files.size,
            totalBytes = publishedBytes
        )
    }

    private fun collectFiles(root: File): List<File> {
        val result = mutableListOf<File>()
        val rootPath = root.canonicalPath
        val excludedDirectories = setOf(
            ".git", ".gradle", ".idea", ".kotlin", ".svn",
            "build", "node_modules", ".venv", "venv", "__pycache__"
        )
        val excludedNames = setOf(
            "local.properties", "google-services.json", "credentials.json",
            "id_rsa", "id_ed25519", ".env"
        )
        val excludedSuffixes = listOf(
            ".keystore", ".jks", ".p12", ".pfx", ".pem", ".key"
        )

        fun visit(directory: File) {
            val children = directory.listFiles()
                ?: throw IllegalStateException("Could not read workspace directory: ${directory.name}")
            children.sortedBy { it.name }.forEach { child ->
                if (child.isDirectory) {
                    if (child.name !in excludedDirectories) visit(child)
                } else if (child.isFile) {
                    val canonical = child.canonicalFile
                    require(canonical.path.startsWith(rootPath + File.separator)) {
                        "Workspace contains a path that resolves outside its root"
                    }
                    require(canonical.path == child.absolutePath) {
                        "Workspace symlinks are not publishable: ${child.name}"
                    }
                    val name = child.name
                    val excluded = name in excludedNames ||
                        name.startsWith(".env.") ||
                        name.startsWith("secrets.") ||
                        name.startsWith("credentials.") ||
                        excludedSuffixes.any { name.endsWith(it, ignoreCase = true) }
                    if (!excluded) {
                        require(child.length() <= maxFileBytes) {
                            "File exceeds per-file upload limit: ${child.name}"
                        }
                        result += child
                        require(result.size <= maxFiles) {
                            "Workspace exceeds the $maxFiles-file upload limit"
                        }
                    }
                }
            }
        }
        visit(root)
        return result
    }

    private fun validateRelativePath(path: String) {
        require(path.isNotBlank() && !path.startsWith("/") && !path.contains('\\')) {
            "Invalid workspace-relative path"
        }
        val segments = path.split('/')
        require(segments.none { it.isBlank() || it == "." || it == ".." }) {
            "Invalid workspace-relative path"
        }
    }

    private fun validateRepository(repository: String) {
        val parts = repository.split('/')
        require(parts.size == 2 && parts.all {
            it.isNotBlank() && it != "." && it != ".." &&
                it.matches(Regex("[A-Za-z0-9_.-]+"))
        }) { "Repository must use owner/name format" }
    }

    private fun request(method: String, path: String, body: String? = null): String {
        val response = transport.execute(method, path, body)
        if (response.statusCode !in 200..299) {
            throw GitHubApiException(response.statusCode, response.body)
        }
        return response.body
    }

    private fun urlEncode(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")
}


/** Small RFC 4648 encoder to keep the publisher compatible with minSdk 24. */
private fun encodeBase64(bytes: ByteArray): String {
    val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    val output = StringBuilder(((bytes.size + 2) / 3) * 4)
    var index = 0
    while (index < bytes.size) {
        val first = bytes[index].toInt() and 0xff
        val hasSecond = index + 1 < bytes.size
        val hasThird = index + 2 < bytes.size
        val second = if (hasSecond) bytes[index + 1].toInt() and 0xff else 0
        val third = if (hasThird) bytes[index + 2].toInt() and 0xff else 0

        output.append(alphabet[first ushr 2])
        output.append(alphabet[((first and 0x03) shl 4) or (second ushr 4)])
        output.append(if (hasSecond) alphabet[((second and 0x0f) shl 2) or (third ushr 6)] else '=')
        output.append(if (hasThird) alphabet[third and 0x3f] else '=')
        index += 3
    }
    return output.toString()
}

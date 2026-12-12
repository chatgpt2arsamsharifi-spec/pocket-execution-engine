package com.pocketexecutionengine.app

import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

data class ArtifactHttpResponse(
    val statusCode: Int,
    val redirectLocation: String? = null,
    val body: InputStream? = null
)

fun interface ArtifactHttpTransport {
    fun execute(url: String, bearerToken: String?): ArtifactHttpResponse
}

class UrlConnectionArtifactHttpTransport : ArtifactHttpTransport {
    override fun execute(url: String, bearerToken: String?): ArtifactHttpResponse {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 15_000
        connection.readTimeout = 60_000
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        if (bearerToken != null) {
            require(URL(url).host.equals("api.github.com", ignoreCase = true)) {
                "Bearer credentials may only be sent to api.github.com"
            }
            connection.setRequestProperty("Authorization", "Bearer $bearerToken")
        }
        val status = connection.responseCode
        if (status in 300..399) {
            val location = connection.getHeaderField("Location")
            connection.disconnect()
            return ArtifactHttpResponse(status, redirectLocation = location)
        }
        val stream = if (status in 200..299) connection.inputStream else connection.errorStream
        return ArtifactHttpResponse(
            statusCode = status,
            body = stream?.let { DisconnectingInputStream(it, connection) }
        )
    }

    private class DisconnectingInputStream(
        input: InputStream,
        private val connection: HttpURLConnection
    ) : java.io.FilterInputStream(input) {
        override fun close() {
            try {
                super.close()
            } finally {
                connection.disconnect()
            }
        }
    }
}

data class DownloadedBuildArtifact(
    val archive: File,
    val extractedDirectory: File,
    val apkFiles: List<File>,
    val metadataFiles: List<File>,
    val archiveBytes: Long
)

/**
 * Downloads a workflow artifact through GitHub's authenticated API redirect,
 * then extracts only APKs and build-info.json into a bounded workspace folder.
 * The bearer token is never forwarded to the signed artifact-storage URL.
 */
class GitHubArtifactDownloader(
    private val tokenProvider: () -> String,
    private val transport: ArtifactHttpTransport = UrlConnectionArtifactHttpTransport(),
    private val maxArchiveBytes: Long = 150L * 1024L * 1024L,
    private val maxExpandedBytes: Long = 200L * 1024L * 1024L,
    private val maxEntries: Int = 20
) {
    fun downloadAndExtract(
        repository: String,
        artifactId: Long,
        destinationRoot: File
    ): DownloadedBuildArtifact {
        validateRepository(repository)
        require(artifactId > 0) { "Invalid artifact ID" }
        require(maxArchiveBytes > 0 && maxExpandedBytes > 0 && maxEntries in 1..100) {
            "Invalid artifact download limits"
        }
        require(destinationRoot.exists() || destinationRoot.mkdirs()) {
            "Could not create artifact destination"
        }
        val root = destinationRoot.canonicalFile
        require(root.isDirectory) { "Artifact destination is not a directory" }

        val apiUrl = "https://api.github.com/repos/$repository/actions/artifacts/$artifactId/zip"
        var response = transport.execute(apiUrl, tokenProvider())
        var redirects = 0
        while (response.statusCode in 300..399) {
            require(redirects < 3) { "Too many artifact download redirects" }
            val location = response.redirectLocation
                ?: throw IllegalStateException("GitHub artifact redirect did not include a location")
            val next = URL(URL(apiUrl), location)
            require(next.protocol.equals("https", ignoreCase = true)) {
                "Artifact download redirect must use HTTPS"
            }
            require(!next.host.equals("api.github.com", ignoreCase = true)) {
                "Unexpected redirect back to GitHub API"
            }
            response = transport.execute(next.toString(), null)
            redirects++
        }
        if (response.statusCode !in 200..299) {
            response.body?.close()
            throw GitHubApiException(response.statusCode, "Artifact download failed")
        }

        val archive = File(root, "artifact-$artifactId.zip")
        val temporary = File(root, ".artifact-$artifactId.part")
        var archiveBytes = 0L
        try {
            val input = response.body
                ?: throw IllegalStateException("Artifact response did not contain a body")
            input.use { source ->
                FileOutputStream(temporary).use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val count = source.read(buffer)
                        if (count < 0) break
                        archiveBytes += count
                        require(archiveBytes <= maxArchiveBytes) {
                            "Artifact archive exceeds the $maxArchiveBytes-byte limit"
                        }
                        output.write(buffer, 0, count)
                    }
                }
            }
            if (archive.exists()) require(archive.delete()) { "Could not replace previous artifact archive" }
            require(temporary.renameTo(archive)) { "Could not finalize artifact archive" }
        } catch (error: Exception) {
            temporary.delete()
            throw error
        }

        val extracted = File(root, "run-$artifactId")
        val staging = File(root, ".run-$artifactId-staging")
        deleteRecursively(staging)
        require(staging.mkdirs()) { "Could not create artifact staging directory" }
        val apkPaths = mutableListOf<String>()
        val metadataPaths = mutableListOf<String>()
        var expandedBytes = 0L
        var entries = 0
        try {
            ZipInputStream(BufferedInputStream(archive.inputStream())).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    entries++
                    require(entries <= maxEntries) { "Artifact contains too many entries" }
                    val name = entry.name
                    val normalizedName = if (entry.isDirectory) name.removeSuffix("/") else name
                    require(isSafeRelativePath(normalizedName)) {
                        "Unsafe artifact entry: $name"
                    }
                    if (entry.isDirectory) {
                        val directory = File(staging, normalizedName).canonicalFile
                        require(directory.path.startsWith(staging.canonicalPath + File.separator)) {
                            "Artifact directory escapes destination"
                        }
                        require(directory.exists() || directory.mkdirs()) {
                            "Could not create artifact directory"
                        }
                        zip.closeEntry()
                        continue
                    }
                    require(isAllowedArtifactName(normalizedName)) {
                        "Unexpected artifact entry: $name"
                    }
                    val output = File(staging, normalizedName).canonicalFile
                    require(output.path.startsWith(staging.canonicalPath + File.separator)) {
                        "Artifact entry escapes destination"
                    }
                    require(!output.exists()) { "Duplicate artifact entry: $name" }
                    require(output.parentFile?.let { it.exists() || it.mkdirs() } == true) {
                        "Could not create artifact entry directory"
                    }
                    var fileBytes = 0L
                    FileOutputStream(output).use { sink ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        while (true) {
                            val count = zip.read(buffer)
                            if (count < 0) break
                            fileBytes += count
                            expandedBytes += count
                            require(expandedBytes <= maxExpandedBytes) {
                                "Expanded artifact exceeds the $maxExpandedBytes-byte limit"
                            }
                            sink.write(buffer, 0, count)
                        }
                    }
                    if (name.endsWith(".apk", ignoreCase = true)) apkPaths += name
                    if (name.substringAfterLast('/') == "build-info.json") metadataPaths += name
                    zip.closeEntry()
                }
            }
            require(apkPaths.isNotEmpty()) { "Artifact did not contain an APK" }
            deleteRecursively(extracted)
            require(staging.renameTo(extracted)) { "Could not finalize extracted artifact" }
            return DownloadedBuildArtifact(
                archive = archive,
                extractedDirectory = extracted,
                apkFiles = apkPaths.map { File(extracted, it) },
                metadataFiles = metadataPaths.map { File(extracted, it) },
                archiveBytes = archiveBytes
            )
        } catch (error: Exception) {
            deleteRecursively(staging)
            throw error
        }
    }

    private fun isSafeRelativePath(name: String): Boolean {
        if (name.isBlank() || name.startsWith("/") || name.contains('\\')) return false
        val parts = name.split('/')
        return parts.none { it.isBlank() || it == "." || it == ".." }
    }

    private fun isAllowedArtifactName(name: String): Boolean =
        name.endsWith(".apk", ignoreCase = true) ||
            name.substringAfterLast('/') == "build-info.json"

    private fun validateRepository(repository: String) {
        val parts = repository.split('/')
        require(parts.size == 2 && parts.all {
            it.isNotBlank() && it != "." && it != ".." &&
                it.matches(Regex("[A-Za-z0-9_.-]+"))
        }) { "Repository must use owner/name format" }
    }

    private fun deleteRecursively(file: File) {
        if (file.isDirectory) file.listFiles()?.forEach(::deleteRecursively)
        if (file.exists()) require(file.delete()) { "Could not clean artifact staging data" }
    }
}

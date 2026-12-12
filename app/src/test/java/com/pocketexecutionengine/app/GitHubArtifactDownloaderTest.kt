package com.pocketexecutionengine.app

import java.io.ByteArrayInputStream
import java.io.File
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GitHubArtifactDownloaderTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private class FakeTransport(
        private val artifactBytes: ByteArray
    ) : ArtifactHttpTransport {
        val calls = mutableListOf<Pair<String, String?>>()
        override fun execute(url: String, bearerToken: String?): ArtifactHttpResponse {
            calls += url to bearerToken
            return if (calls.size == 1) {
                ArtifactHttpResponse(
                    statusCode = 302,
                    redirectLocation = "https://objects.example.test/signed-artifact"
                )
            } else {
                ArtifactHttpResponse(200, body = ByteArrayInputStream(artifactBytes))
            }
        }
    }

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { output ->
            entries.forEach { (name, content) ->
                output.putNextEntry(ZipEntry(name))
                output.write(content)
                output.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    @Test
    fun downloadsAndExtractsApkWithoutForwardingBearerTokenToRedirectHost() {
        val archive = zip(
            "app/build/outputs/" to byteArrayOf(),
            "app/build/outputs/apk/debug/app-debug.apk" to byteArrayOf(1, 2, 3, 4),
            "app/build/outputs/pee/build-info.json" to """{"run_id":"42"}""".toByteArray()
        )
        val transport = FakeTransport(archive)
        val result = GitHubArtifactDownloader({ "secret-token" }, transport)
            .downloadAndExtract(
                "owner/project",
                42,
                temporaryFolder.newFolder("artifacts")
            )

        assertEquals(2, transport.calls.size)
        assertTrue(transport.calls.first().first.startsWith("https://api.github.com/"))
        assertEquals("secret-token", transport.calls.first().second)
        assertEquals("https://objects.example.test/signed-artifact", transport.calls.last().first)
        assertNull(transport.calls.last().second)
        assertEquals(1, result.apkFiles.size)
        assertEquals("app/build/outputs/apk/debug/app-debug.apk", result.apkFiles.single().relativeTo(result.extractedDirectory).invariantSeparatorsPath)
        assertTrue(result.apkFiles.single().exists())
        assertEquals(1, result.metadataFiles.size)
        assertEquals("app/build/outputs/pee/build-info.json", result.metadataFiles.single().relativeTo(result.extractedDirectory).invariantSeparatorsPath)
        assertEquals("""{"run_id":"42"}""", result.metadataFiles.single().readText())
    }

    @Test
    fun rejectsZipSlipAndDoesNotLeaveExtractedOutput() {
        val transport = FakeTransport(zip("../escape.apk" to byteArrayOf(1)))
        val root = temporaryFolder.newFolder("artifacts")
        try {
            GitHubArtifactDownloader({ "token" }, transport)
                .downloadAndExtract("owner/project", 7, root)
            throw AssertionError("Expected unsafe entry to be rejected")
        } catch (_: IllegalArgumentException) {
            assertFalse(File(root, "escape.apk").exists())
            assertFalse(File(root, "run-7").exists())
        }
    }

    @Test
    fun enforcesArchiveByteLimit() {
        val transport = FakeTransport(zip("app.apk" to ByteArray(100) { 1 }))
        try {
            GitHubArtifactDownloader(
                tokenProvider = { "token" },
                transport = transport,
                maxArchiveBytes = 10
            ).downloadAndExtract("owner/project", 8, temporaryFolder.newFolder("small"))
            throw AssertionError("Expected archive limit to be enforced")
        } catch (_: IllegalArgumentException) {
            assertTrue(true)
        }
    }

    @Test
    fun rejectsUnexpectedArtifactFiles() {
        val transport = FakeTransport(
            zip(
                "app.apk" to byteArrayOf(1),
                "secrets.txt" to "not allowed".toByteArray()
            )
        )
        try {
            GitHubArtifactDownloader({ "token" }, transport)
                .downloadAndExtract("owner/project", 9, temporaryFolder.newFolder("unexpected"))
            throw AssertionError("Expected unexpected entry to be rejected")
        } catch (_: IllegalArgumentException) {
            assertFalse(File(temporaryFolder.root, "unexpected/run-9").exists())
        }
    }
}

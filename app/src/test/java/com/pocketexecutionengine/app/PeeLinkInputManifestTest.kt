package com.pocketexecutionengine.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import java.nio.file.Files

class PeeLinkInputManifestTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun digest(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    private fun entry(path: String, bytes: ByteArray) = JSONObject()
        .put("path", path)
        .put("size_bytes", bytes.size)
        .put("sha256", digest(bytes))

    @Test fun parsesEmptyAndValidManifests() {
        assertTrue(PeeLinkInputManifest.parse(JSONObject()).isEmpty())
        val bytes = "input-data".toByteArray()
        val parsed = PeeLinkInputManifest.parse(
            JSONObject().put("files", JSONArray().put(entry("data/input.txt", bytes)))
        )
        assertEquals(1, parsed.size)
        assertEquals("data/input.txt", parsed.single().path)
        assertEquals(bytes.size, parsed.single().sizeBytes)
        assertEquals(digest(bytes), parsed.single().sha256)
    }

    @Test fun rejectsTraversalSensitiveAndCaseCollidingPaths() {
        val bytes = byteArrayOf(1)
        listOf("../outside.txt", ".env", "private/token.txt").forEach { path ->
            try {
                PeeLinkInputManifest.parse(
                    JSONObject().put("files", JSONArray().put(entry(path, bytes)))
                )
                fail("Expected unsafe path rejection for $path")
            } catch (expected: IllegalArgumentException) {
                assertTrue(expected.message.orEmpty().isNotBlank())
            }
        }
        val duplicate = JSONObject().put("files", JSONArray()
            .put(entry("Data/input.txt", bytes))
            .put(entry("data/INPUT.txt", bytes)))
        try {
            PeeLinkInputManifest.parse(duplicate)
            fail("Expected case-colliding paths to be rejected")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("duplicate"))
        }
    }

    @Test fun rejectsManifestWhoseAggregateSizeExceedsFiveMiB() {
        val files = JSONArray()
        repeat(6) { index ->
            files.put(JSONObject()
                .put("path", "payload-$index.bin")
                .put("size_bytes", PeeLinkInputManifest.MAX_FILE_BYTES)
                .put("sha256", "a".repeat(64)))
        }
        try {
            PeeLinkInputManifest.parse(JSONObject().put("files", files))
            fail("Expected aggregate size rejection")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("total"))
        }
    }

    @Test fun rejectsNonArrayFilesField() {
        try {
            PeeLinkInputManifest.parse(JSONObject().put("files", "input.txt"))
            fail("Expected files array validation")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("array"))
        }
    }

    @Test fun rejectsInputPathsDeeperThanWorkspaceSnapshotLimit() {
        val path = (0..WorkspaceSnapshot.MAX_DIRECTORY_DEPTH)
            .joinToString("/") { "d" } + "/input.txt"
        val bytes = byteArrayOf(1)
        try {
            PeeLinkInputManifest.parse(
                JSONObject().put("files", JSONArray().put(entry(path, bytes)))
            )
            fail("Expected excessive input path depth rejection")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("directory depth"))
        }
    }

    @Test fun rejectsUnknownFieldsInvalidHashesAndOversizedManifest() {
        val bytes = byteArrayOf(1)
        val unknown = JSONObject().put("files", JSONArray().put(
            entry("input.txt", bytes).put("remote_path", "somewhere/else")
        ))
        try {
            PeeLinkInputManifest.parse(unknown)
            fail("Expected unknown manifest field rejection")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("unsupported"))
        }

        val invalidHash = JSONObject().put("files", JSONArray().put(
            JSONObject().put("path", "input.txt").put("size_bytes", 1).put("sha256", "bad")
        ))
        try {
            PeeLinkInputManifest.parse(invalidHash)
            fail("Expected invalid digest rejection")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("SHA-256"))
        }

        val many = JSONArray()
        repeat(PeeLinkInputManifest.MAX_FILES + 1) { index ->
            many.put(entry("file-$index.txt", bytes))
        }
        try {
            PeeLinkInputManifest.parse(JSONObject().put("files", many))
            fail("Expected too many files rejection")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("file limit"))
        }
    }

    @Test fun materializesVerifiedInputsIntoNewWorkspaceFiles() {
        val root = temporary.newFolder("workspace")
        val bytes = byteArrayOf(0, 1, 2, 10, 13, -1)
        val manifest = listOf(PeeLinkInputFile("assets/raw.bin", bytes.size, digest(bytes)))
        val result = PeeLinkInputMaterializer.materialize(
            root,
            "task-00000001",
            manifest,
            download = { path, maxBytes ->
                assertEquals("assets/raw.bin", path)
                assertEquals(bytes.size, maxBytes)
                bytes
            }
        )

        assertArrayEquals(bytes, File(root, "assets/raw.bin").readBytes())
        assertEquals("assets/raw.bin", result.getJSONObject(0).getString("path"))
        assertEquals(bytes.size, result.getJSONObject(0).getInt("size_bytes"))
    }

    @Test fun acceptsAlreadyMaterializedIdenticalInputWithoutOverwritingIt() {
        val root = temporary.newFolder("workspace")
        val bytes = "same-input".toByteArray()
        val target = File(root, "data/input.txt")
        target.parentFile?.mkdirs()
        target.writeBytes(bytes)
        val manifest = listOf(PeeLinkInputFile("data/input.txt", bytes.size, digest(bytes)))

        val result = PeeLinkInputMaterializer.materialize(
            root,
            "task-00000001",
            manifest,
            download = { _, _ -> bytes }
        )

        assertEquals("same-input", target.readText())
        assertEquals(1, result.length())
    }

    @Test fun wrapsGitHubTransportFailuresForSafeWorkerRetry() {
        val root = temporary.newFolder("workspace")
        val bytes = "input".toByteArray()
        val manifest = listOf(PeeLinkInputFile("input.txt", bytes.size, digest(bytes)))
        val networkError = java.io.IOException("offline")
        try {
            PeeLinkInputMaterializer.materialize(
                root,
                "task-00000001",
                manifest,
                download = { _, _ -> throw networkError }
            )
            fail("Expected transport failure")
        } catch (expected: PeeLinkInputTransportException) {
            assertSame(networkError, expected.original)
        }
        assertFalse(File(root, "input.txt").exists())
    }

    @Test fun rejectsDigestMismatchWithoutCreatingWorkspaceFiles() {
        val root = temporary.newFolder("workspace")
        val bytes = "tampered".toByteArray()
        val manifest = listOf(PeeLinkInputFile("data/input.txt", bytes.size, "0".repeat(64)))
        try {
            PeeLinkInputMaterializer.materialize(root, "task-00000001", manifest, { _, _ -> bytes })
            fail("Expected digest mismatch")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("SHA-256"))
        }
        assertFalse(File(root, "data").exists())
    }

    @Test fun refusesOverwriteAndRollsBackEarlierFilesFromSameManifest() {
        val root = temporary.newFolder("workspace")
        File(root, "existing.txt").writeText("keep")
        val first = "first".toByteArray()
        val second = "second".toByteArray()
        val manifest = listOf(
            PeeLinkInputFile("new/first.txt", first.size, digest(first)),
            PeeLinkInputFile("existing.txt", second.size, digest(second))
        )
        try {
            PeeLinkInputMaterializer.materialize(root, "task-00000001", manifest) { path, _ ->
                if (path == "new/first.txt") first else second
            }
            fail("Expected existing target rejection")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("already exists"))
        }
        assertEquals("keep", File(root, "existing.txt").readText())
        assertFalse(File(root, "new/first.txt").exists())
        assertFalse(File(root, "new").exists())
    }

    @Test fun rejectsWorkspaceRootWhenItIsASymbolicLink() {
        val actual = temporary.newFolder("actual-workspace")
        val linked = File(temporary.root, "linked-workspace")
        Files.createSymbolicLink(linked.toPath(), actual.toPath())
        val bytes = "root".toByteArray()
        val manifest = listOf(PeeLinkInputFile("input.txt", bytes.size, digest(bytes)))

        try {
            PeeLinkInputMaterializer.materialize(linked, "task-00000001", manifest, { _, _ -> bytes })
            fail("Expected symbolic-link workspace root rejection")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("workspace root"))
        }
        assertFalse(File(actual, "input.txt").exists())
    }

    @Test fun preservesGitHubRateLimitRetryMetadataInTransportFailure() {
        val root = temporary.newFolder("workspace")
        val bytes = "input".toByteArray()
        val manifest = listOf(PeeLinkInputFile("input.txt", bytes.size, digest(bytes)))
        val retryAt = java.time.Instant.parse("2026-12-11T12:05:00Z")
        val rateLimit = GitHubApiException(429, "rate limited", retryAt)

        try {
            PeeLinkInputMaterializer.materialize(
                root,
                "task-00000001",
                manifest,
                download = { _, _ -> throw rateLimit }
            )
            fail("Expected rate-limit transport failure")
        } catch (expected: PeeLinkInputTransportException) {
            assertSame(rateLimit, expected.original)
            assertEquals(retryAt, (expected.original as GitHubApiException).retryAt)
        }
        assertFalse(File(root, "input.txt").exists())
    }

    @Test fun rejectsSymbolicLinkParentsWithoutWritingOutsideWorkspace() {
        val root = temporary.newFolder("workspace")
        val outside = temporary.newFolder("outside")
        Files.createSymbolicLink(File(root, "linked").toPath(), outside.toPath())
        val bytes = "blocked".toByteArray()
        val manifest = listOf(PeeLinkInputFile("linked/out.txt", bytes.size, digest(bytes)))
        try {
            PeeLinkInputMaterializer.materialize(root, "task-00000001", manifest, { _, _ -> bytes })
            fail("Expected symbolic-link parent rejection")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("symbolic link"))
        }
        assertFalse(File(outside, "out.txt").exists())
    }

    @Test fun rollsBackFilesWhenOwnerCancelsDuringCommit() {
        val root = temporary.newFolder("workspace")
        val first = "one".toByteArray()
        val second = "two".toByteArray()
        val manifest = listOf(
            PeeLinkInputFile("a.txt", first.size, digest(first)),
            PeeLinkInputFile("b.txt", second.size, digest(second))
        )
        var checks = 0
        try {
            PeeLinkInputMaterializer.materialize(
                root,
                "task-00000001",
                manifest,
                download = { path, _ -> if (path == "a.txt") first else second },
                cancellationRequested = { ++checks >= 6 }
            )
            fail("Expected owner cancellation")
        } catch (expected: PeeLinkInputCancelledException) {
            assertTrue(expected.message.orEmpty().contains("cancellation"))
        }
        assertFalse(File(root, "a.txt").exists())
        assertFalse(File(root, "b.txt").exists())
    }
}

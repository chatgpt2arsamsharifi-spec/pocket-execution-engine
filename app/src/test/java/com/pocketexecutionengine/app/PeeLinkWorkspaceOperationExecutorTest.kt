package com.pocketexecutionengine.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class PeeLinkWorkspaceOperationExecutorTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun permissions(read: Boolean = true, write: Boolean = false) =
        JSONObject()
            .put("allow_workspace_read", read)
            .put("allow_workspace_write", write)

    private fun step(type: String, path: String, extra: JSONObject = JSONObject()) =
        JSONObject(extra.toString()).put("type", type).put("path", path)

    @Test fun listsOnlySafeDirectChildrenInStableOrder() {
        val root = temporary.newFolder("workspace")
        File(root, "z.txt").writeText("z")
        File(root, "a.txt").writeText("a")
        File(root, ".env").writeText("secret")
        File(root, "build").mkdir()

        val result = PeeLinkWorkspaceOperationExecutor.execute(
            root,
            JSONArray().put(step("list_files", "")),
            permissions()
        )

        assertEquals(0, result.exitCode)
        val entries = result.structuredLogs.getJSONObject(0).getJSONArray("entries")
        assertEquals(2, entries.length())
        assertEquals("a.txt", entries.getJSONObject(0).getString("name"))
        assertEquals("z.txt", entries.getJSONObject(1).getString("name"))
    }

    @Test fun readsUtf8FileAndReturnsDigest() {
        val root = temporary.newFolder("workspace")
        File(root, "hello.txt").writeText("سلام PEE", Charsets.UTF_8)

        val result = PeeLinkWorkspaceOperationExecutor.execute(
            root,
            JSONArray().put(step("read_file", "hello.txt")),
            permissions()
        )

        assertEquals(0, result.exitCode)
        val log = result.structuredLogs.getJSONObject(0)
        assertEquals("سلام PEE", log.getString("content"))
        assertEquals(64, log.getString("sha256").length)
    }

    @Test fun createsNewFileAndParentDirectoriesWithWriteGrant() {
        val root = temporary.newFolder("workspace")
        val result = PeeLinkWorkspaceOperationExecutor.execute(
            root,
            JSONArray().put(
                step("write_file", "src/main/hello.py", JSONObject().put("content", "print('PEE')").put("overwrite", false))
            ),
            permissions(read = false, write = true)
        )

        assertEquals(0, result.exitCode)
        assertEquals("print('PEE')", File(root, "src/main/hello.py").readText())
        assertEquals("added", result.structuredLogs.getJSONObject(0).getString("change"))
    }

    @Test fun refusesOverwriteUnlessExplicitlyGrantedByStep() {
        val root = temporary.newFolder("workspace")
        val target = File(root, "existing.txt")
        target.writeText("original")
        val result = PeeLinkWorkspaceOperationExecutor.execute(
            root,
            JSONArray().put(step("write_file", "existing.txt", JSONObject().put("content", "replacement").put("overwrite", false))),
            permissions(read = false, write = true)
        )

        assertEquals(1, result.exitCode)
        assertEquals("original", target.readText())
    }

    @Test fun overwritesOnlyWhenExplicitBooleanIsTrue() {
        val root = temporary.newFolder("workspace")
        val target = File(root, "existing.txt")
        target.writeText("original")
        val result = PeeLinkWorkspaceOperationExecutor.execute(
            root,
            JSONArray().put(step("write_file", "existing.txt", JSONObject().put("content", "replacement").put("overwrite", true))),
            permissions(read = false, write = true)
        )

        assertEquals(0, result.exitCode)
        assertEquals("replacement", target.readText())
        assertEquals("modified", result.structuredLogs.getJSONObject(0).getString("change"))
    }

    @Test fun readAndWriteNeedSeparateExplicitPermissions() {
        val root = temporary.newFolder("workspace")
        File(root, "input.txt").writeText("data")
        val readDenied = PeeLinkWorkspaceOperationExecutor.execute(
            root, JSONArray().put(step("read_file", "input.txt")), permissions(read = false)
        )
        val writeDenied = PeeLinkWorkspaceOperationExecutor.execute(
            root,
            JSONArray().put(step("write_file", "out.txt", JSONObject().put("content", "x").put("overwrite", false))),
            permissions(read = true, write = false)
        )
        assertEquals(1, readDenied.exitCode)
        assertEquals(1, writeDenied.exitCode)
        assertFalse(File(root, "out.txt").exists())
    }

    @Test fun rejectsTraversalAndSensitivePaths() {
        val root = temporary.newFolder("workspace")
        val traversal = PeeLinkWorkspaceOperationExecutor.execute(
            root, JSONArray().put(step("read_file", "../private.txt")), permissions()
        )
        val sensitive = PeeLinkWorkspaceOperationExecutor.execute(
            root, JSONArray().put(step("read_file", ".env")), permissions()
        )
        assertEquals(1, traversal.exitCode)
        assertEquals(1, sensitive.exitCode)
    }

    @Test fun rejectsUnknownFieldsAndUnsupportedDeleteOperation() {
        val root = temporary.newFolder("workspace")
        val unknown = step("read_file", "a.txt").put("outside_path", "/sdcard")
        val delete = step("delete_file", "a.txt")
        assertEquals(1, PeeLinkWorkspaceOperationExecutor.execute(
            root, JSONArray().put(unknown), permissions()
        ).exitCode)
        assertEquals(1, PeeLinkWorkspaceOperationExecutor.execute(
            root, JSONArray().put(delete), permissions()
        ).exitCode)
    }

    @Test fun rejectsSymbolicLinksForReadAndWriteAndHidesThemFromListings() {
        val root = temporary.newFolder("workspace")
        val outside = temporary.newFile("outside.txt")
        outside.writeText("do not modify")
        val link = File(root, "linked.txt")
        Files.createSymbolicLink(link.toPath(), outside.toPath())

        val read = PeeLinkWorkspaceOperationExecutor.execute(
            root, JSONArray().put(step("read_file", "linked.txt")), permissions()
        )
        val write = PeeLinkWorkspaceOperationExecutor.execute(
            root,
            JSONArray().put(
                step("write_file", "linked.txt", JSONObject()
                    .put("content", "replacement").put("overwrite", true))
            ),
            permissions(read = false, write = true)
        )
        val listing = PeeLinkWorkspaceOperationExecutor.execute(
            root, JSONArray().put(step("list_files", "")), permissions()
        )

        assertEquals(1, read.exitCode)
        assertEquals(1, write.exitCode)
        assertEquals("do not modify", outside.readText())
        val entries = listing.structuredLogs.getJSONObject(0).getJSONArray("entries")
        assertEquals(0, entries.length())
    }

    @Test fun enforcesTotalReadAndWriteBudgets() {
        val root = temporary.newFolder("workspace")
        File(root, "a.txt").writeText("a".repeat(PeeLinkWorkspaceOperationExecutor.MAX_READ_BYTES))
        File(root, "b.txt").writeText("b".repeat(PeeLinkWorkspaceOperationExecutor.MAX_READ_BYTES))
        File(root, "c.txt").writeText("c")
        val read = PeeLinkWorkspaceOperationExecutor.execute(
            root,
            JSONArray().put(step("read_file", "a.txt")).put(step("read_file", "b.txt")).put(step("read_file", "c.txt")),
            permissions()
        )
        val large = "x".repeat(PeeLinkWorkspaceOperationExecutor.MAX_WRITE_BYTES)
        val write = PeeLinkWorkspaceOperationExecutor.execute(
            root,
            JSONArray()
                .put(step("write_file", "a.bin", JSONObject().put("content", large).put("overwrite", false)))
                .put(step("write_file", "b.bin", JSONObject().put("content", large).put("overwrite", false)))
                .put(step("write_file", "c.bin", JSONObject().put("content", large).put("overwrite", false)))
                .put(step("write_file", "d.bin", JSONObject().put("content", large).put("overwrite", false)))
                .put(step("write_file", "e.bin", JSONObject().put("content", large).put("overwrite", false)))
                .put(step("write_file", "f.bin", JSONObject().put("content", large).put("overwrite", false)))
                .put(step("write_file", "g.bin", JSONObject().put("content", large).put("overwrite", false)))
                .put(step("write_file", "h.bin", JSONObject().put("content", large).put("overwrite", false)))
                .put(step("write_file", "i.bin", JSONObject().put("content", large).put("overwrite", false)))
                .put(step("write_file", "j.bin", JSONObject().put("content", large).put("overwrite", false))),
            permissions(read = false, write = true)
        )
        assertEquals(1, read.exitCode)
        assertEquals(1, write.exitCode)
        assertFalse(File(root, "j.bin").exists())
    }

    @Test fun preservesEarlierSuccessfulWritesWhenLaterOperationFails() {
        val root = temporary.newFolder("workspace")
        File(root, "second.txt").writeText("original")
        val result = PeeLinkWorkspaceOperationExecutor.execute(
            root,
            JSONArray()
                .put(step("write_file", "first.txt", JSONObject()
                    .put("content", "persisted").put("overwrite", false)))
                .put(step("write_file", "second.txt", JSONObject()
                    .put("content", "rejected").put("overwrite", false))),
            permissions(read = true, write = true)
        )

        assertEquals(1, result.exitCode)
        assertEquals("persisted", File(root, "first.txt").readText())
        assertEquals("original", File(root, "second.txt").readText())
        assertEquals(1, result.structuredLogs.length())
    }

    @Test fun enforcesWorkspaceOperationDeadlineBeforeStartingSideEffects() {
        val root = temporary.newFolder("workspace")
        val result = PeeLinkWorkspaceOperationExecutor.execute(
            root,
            JSONArray().put(
                step("write_file", "must-not-exist.txt", JSONObject()
                    .put("content", "blocked").put("overwrite", false))
            ),
            permissions(read = false, write = true),
            timeBudgetMillis = 0L
        )

        assertTrue(result.timedOut)
        assertFalse(result.cancelled)
        assertEquals(PeeLinkWorkspaceOperationExecutor.TASK_TIMEOUT_EXIT_CODE, result.exitCode)
        assertEquals("task_timeout", result.errors.getJSONObject(0).getString("type"))
        assertFalse(File(root, "must-not-exist.txt").exists())
    }

    @Test fun deadlineIsRecheckedAfterCancellationProbeBeforeSideEffects() {
        val root = temporary.newFolder("workspace")
        val result = PeeLinkWorkspaceOperationExecutor.execute(
            root,
            JSONArray().put(
                step("write_file", "must-not-exist.txt", JSONObject()
                    .put("content", "blocked").put("overwrite", false))
            ),
            permissions(read = false, write = true),
            cancellationRequested = {
                Thread.sleep(250)
                false
            },
            timeBudgetMillis = 100L
        )

        assertTrue(result.timedOut)
        assertFalse(result.cancelled)
        assertFalse(File(root, "must-not-exist.txt").exists())
    }

    @Test fun checksCancellationBetweenOperations() {
        val root = temporary.newFolder("workspace")
        File(root, "a.txt").writeText("a")
        var checks = 0
        val result = PeeLinkWorkspaceOperationExecutor.execute(
            root,
            JSONArray().put(step("read_file", "a.txt")).put(step("read_file", "a.txt")),
            permissions(),
            cancellationRequested = { ++checks >= 2 }
        )
        assertTrue(result.cancelled)
        assertEquals(1, result.structuredLogs.length())
    }
}

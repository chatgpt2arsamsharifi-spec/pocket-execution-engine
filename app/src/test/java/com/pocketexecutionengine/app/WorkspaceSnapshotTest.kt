package com.pocketexecutionengine.app

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WorkspaceSnapshotTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun detectsAddedModifiedAndDeletedFilesByHash() {
        val root = temporary.newFolder("workspace")
        java.io.File(root, "same.txt").writeText("same")
        java.io.File(root, "changed.txt").writeText("before")
        java.io.File(root, "removed.txt").writeText("remove")
        val reports = java.io.File(root, "reports").apply { mkdirs() }
        java.io.File(reports, "detail.txt").writeText("nested")
        val before = WorkspaceSnapshot.capture(root)
        assertTrue(before.files.containsKey("reports/detail.txt"))

        java.io.File(root, "changed.txt").writeText("after")
        java.io.File(root, "removed.txt").delete()
        java.io.File(root, "added.txt").writeText("new")
        val after = WorkspaceSnapshot.capture(root)

        val changes = after.changesFrom(before)
        val byPath = (0 until changes.length()).map { changes.getJSONObject(it) }
            .associateBy { it.getString("path") }
        assertEquals("modified", byPath["changed.txt"]?.getString("change"))
        assertEquals("deleted", byPath["removed.txt"]?.getString("change"))
        assertEquals("added", byPath["added.txt"]?.getString("change"))
        assertFalse(byPath.containsKey("same.txt"))
    }

    @Test
    fun excludesBuildFoldersAndCredentialLikeFiles() {
        val root = temporary.newFolder("workspace")
        java.io.File(root, "main.py").writeText("print(1)")
        java.io.File(root, ".env").writeText("SECRET=value")
        java.io.File(root, "token.pem").writeText("private")
        val build = java.io.File(root, "build").apply { mkdirs() }
        java.io.File(build, "generated.txt").writeText("ignored")
        val secrets = java.io.File(root, "Secrets").apply { mkdirs() }
        java.io.File(secrets, "token.txt").writeText("ignored too")

        val snapshot = WorkspaceSnapshot.capture(root)
        assertEquals(setOf("main.py"), snapshot.files.keys)
    }

    @Test
    fun rejectsDirectoriesThatExceedTheSnapshotEntryLimitBeforeSorting() {
        val root = temporary.newFolder("wide-workspace")
        repeat(WorkspaceSnapshot.MAX_DIRECTORY_ENTRIES + 1) { index ->
            java.io.File(root, "entry-$index.txt").writeText("")
        }

        try {
            WorkspaceSnapshot.capture(root)
            fail("Expected oversized directory to be rejected")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message.orEmpty().contains("entry snapshot limit"))
        }
    }

    @Test
    fun rejectsWorkspaceTreesThatExceedTheSnapshotDepthLimit() {
        val root = temporary.newFolder("deep-workspace")
        var current = root
        repeat(WorkspaceSnapshot.MAX_DIRECTORY_DEPTH + 1) { index ->
            current = java.io.File(current, "level-$index").apply {
                assertTrue("Could not create nested directory", mkdir())
            }
        }
        java.io.File(current, "leaf.txt").writeText("deep")

        try {
            WorkspaceSnapshot.capture(root)
            fail("Expected excessive directory depth to be rejected")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message.orEmpty().contains("maximum directory depth"))
        }
    }

    @Test
    fun outputPathValidationRejectsTraversalAndSensitiveTargets() {
        listOf("../secret.txt", "/absolute.txt", "folder\\secret.txt", ".env", "folder/id_rsa", "build/out.txt").forEach { path ->
            try {
                WorkspaceSnapshot.validateRelativePath(path)
                fail("Expected path to be rejected: $path")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
        WorkspaceSnapshot.validateRelativePath("reports/result.json")
    }

    @Test
    fun readsOnlyBoundedWorkspaceFiles() {
        val root = temporary.newFolder("workspace")
        java.io.File(root, "report.txt").writeBytes(byteArrayOf(0, 1, 2, 255.toByte()))
        assertArrayEquals(
            byteArrayOf(0, 1, 2, 255.toByte()),
            WorkspaceSnapshot.readForUpload(root, "report.txt", 8)
        )
        try {
            WorkspaceSnapshot.readForUpload(root, "report.txt", 3)
            fail("Expected size limit to reject file")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }
}

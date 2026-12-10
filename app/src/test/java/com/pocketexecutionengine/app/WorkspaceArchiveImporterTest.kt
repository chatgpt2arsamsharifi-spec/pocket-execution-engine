package com.pocketexecutionengine.app

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceArchiveImporterTest {
    @Test
    fun importsFilesAndReplacesPreviousWorkspace() {
        val parent = createTempDir(prefix = "pee-import-test-")
        try {
            val root = File(parent, "workspace").apply { mkdirs() }
            File(root, "old.txt").writeText("old")
            val zip = File(parent, "project.zip")
            writeZip(zip, "app/Main.kt" to "fun main() = Unit", "README.md" to "new")
            val result = WorkspaceArchiveImporter.importZip(zip, root)
            assertEquals(2, result.fileCount)
            assertEquals("fun main() = Unit", File(root, "app/Main.kt").readText())
            assertEquals("new", File(root, "README.md").readText())
            assertFalse(File(root, "old.txt").exists())
        } finally {
            parent.deleteRecursively()
        }
    }

    @Test
    fun rejectsZipSlipAndLeavesWorkspaceUntouched() {
        val parent = createTempDir(prefix = "pee-import-test-")
        try {
            val root = File(parent, "workspace").apply { mkdirs() }
            File(root, "keep.txt").writeText("safe")
            val zip = File(parent, "malicious.zip")
            writeZip(zip, "../outside.txt" to "bad")
            try {
                WorkspaceArchiveImporter.importZip(zip, root)
                throw AssertionError("Expected invalid path to be rejected")
            } catch (_: IllegalArgumentException) {
                assertEquals("safe", File(root, "keep.txt").readText())
                assertFalse(File(parent, "outside.txt").exists())
            }
        } finally {
            parent.deleteRecursively()
        }
    }

    @Test
    fun enforcesExpandedSizeLimit() {
        val parent = createTempDir(prefix = "pee-import-test-")
        try {
            val root = File(parent, "workspace").apply { mkdirs() }
            val zip = File(parent, "large.zip")
            writeZip(zip, "large.txt" to "123456789")
            try {
                WorkspaceArchiveImporter.importZip(zip, root, maxUncompressedBytes = 4)
                throw AssertionError("Expected size limit to be enforced")
            } catch (_: IllegalArgumentException) {
                assertTrue(root.listFiles().isNullOrEmpty())
            }
        } finally {
            parent.deleteRecursively()
        }
    }

    @Test
    fun rejectsFileThatConflictsWithPreviouslyExtractedChild() {
        val parent = createTempDir(prefix = "pee-import-test-")
        try {
            val root = File(parent, "workspace").apply { mkdirs() }
            val zip = File(parent, "conflict.zip")
            writeZip(zip, "folder/child.txt" to "child", "folder" to "file")
            try {
                WorkspaceArchiveImporter.importZip(zip, root)
                throw AssertionError("Expected file/directory conflict to be rejected")
            } catch (_: IllegalArgumentException) {
                assertTrue(root.listFiles().isNullOrEmpty())
            }
        } finally {
            parent.deleteRecursively()
        }
    }

    @Test
    fun enforcesFileCountLimit() {
        val parent = createTempDir(prefix = "pee-import-test-")
        try {
            val root = File(parent, "workspace").apply { mkdirs() }
            val zip = File(parent, "many.zip")
            writeZip(zip, "one.txt" to "1", "two.txt" to "2")
            try {
                WorkspaceArchiveImporter.importZip(zip, root, maxFiles = 1)
                throw AssertionError("Expected file count limit to be enforced")
            } catch (_: IllegalArgumentException) {
                assertTrue(root.listFiles().isNullOrEmpty())
            }
        } finally {
            parent.deleteRecursively()
        }
    }

    @Test
    fun rejectsDuplicateNormalizedPaths() {
        val parent = createTempDir(prefix = "pee-import-test-")
        try {
            val root = File(parent, "workspace").apply { mkdirs() }
            val zip = File(parent, "duplicate.zip")
            writeZip(zip, "a/" to "", "a" to "two")
            try {
                WorkspaceArchiveImporter.importZip(zip, root)
                throw AssertionError("Expected duplicate path to be rejected")
            } catch (_: IllegalArgumentException) {
                assertTrue(root.listFiles().isNullOrEmpty())
            }
        } finally {
            parent.deleteRecursively()
        }
    }

    private fun writeZip(file: File, vararg entries: Pair<String, String>) {
        ZipOutputStream(file.outputStream()).use { zip ->
            entries.forEach { (name, value) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(value.toByteArray())
                zip.closeEntry()
            }
        }
    }
}

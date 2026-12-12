package com.pocketexecutionengine.app

import java.io.File
import java.util.zip.ZipInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceArchiveExporterTest {
    @Test
    fun exportsSourceFilesAndOmitsCachesAndCredentialFiles() {
        val root = createTempDir(prefix = "pee-workspace-")
        val outputDir = createTempDir(prefix = "pee-output-")
        try {
            File(root, "app/src").mkdirs()
            File(root, "app/src/Main.kt").writeText("fun main() = Unit")
            File(root, "README.md").writeText("project")
            File(root, ".env").writeText("TOKEN=secret")
            File(root, "signing.jks").writeText("private-key")
            File(root, "build").mkdirs()
            File(root, "build/cache.bin").writeText("cache")
            File(root, ".git").mkdirs()
            File(root, ".git/config").writeText("git metadata")

            val archive = File(outputDir, "workspace.zip")
            val result = WorkspaceArchiveExporter.export(root, archive)
            val names = mutableSetOf<String>()
            ZipInputStream(archive.inputStream()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    names += entry.name
                    zip.closeEntry()
                }
            }

            assertEquals(2, result.fileCount)
            assertTrue(names.contains("README.md"))
            assertTrue(names.contains("app/src/Main.kt"))
            assertFalse(names.any { it.contains(".env") })
            assertFalse(names.any { it.contains("signing.jks") })
            assertFalse(names.any { it.startsWith("build/") })
            assertFalse(names.any { it.startsWith(".git/") })
        } finally {
            root.deleteRecursively()
            outputDir.deleteRecursively()
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun refusesArchiveDestinationInsideWorkspace() {
        val root = createTempDir(prefix = "pee-workspace-")
        try {
            WorkspaceArchiveExporter.export(root, File(root, "workspace.zip"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun enforcesFileCountLimit() {
        val root = createTempDir(prefix = "pee-workspace-")
        val outputDir = createTempDir(prefix = "pee-output-")
        try {
            File(root, "one.txt").writeText("1")
            File(root, "two.txt").writeText("2")
            WorkspaceArchiveExporter.export(root, File(outputDir, "workspace.zip"), maxFiles = 1)
        } finally {
            root.deleteRecursively()
            outputDir.deleteRecursively()
        }
    }
}

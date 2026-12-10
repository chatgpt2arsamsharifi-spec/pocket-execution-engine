package com.pocketexecutionengine.app

import java.io.File
import org.junit.Test

class WorkspaceArchiveExporterSizeLimitTest {
    @Test(expected = IllegalArgumentException::class)
    fun rejectsWorkspaceLargerThanConfiguredByteLimit() {
        val root = createTempDir(prefix = "pee-workspace-")
        val outputDir = createTempDir(prefix = "pee-output-")
        try {
            File(root, "large.txt").writeText("this content is larger than four bytes")
            WorkspaceArchiveExporter.export(
                workspaceRoot = root,
                destination = File(outputDir, "workspace.zip"),
                maxUncompressedBytes = 4
            )
        } finally {
            root.deleteRecursively()
            outputDir.deleteRecursively()
        }
    }
}

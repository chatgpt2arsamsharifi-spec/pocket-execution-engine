package com.pocketexecutionengine.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class KotlinProjectInspectorTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun identifiesAndroidGradleProjectAndSeparatesProductionFromTestSources() {
        val root = temporaryFolder.newFolder("android-project")
        root.resolve("settings.gradle.kts").writeText("rootProject.name = \"Demo\"")
        root.resolve("build.gradle.kts").writeText(
            "plugins { id(\"com.android.application\") version \"8.13.2\" }"
        )
        root.resolve("gradlew").writeText("#!/bin/sh\n")
        root.resolve("gradle/wrapper").mkdirs()
        root.resolve("gradle/wrapper/gradle-wrapper.properties").writeText("distributionUrl=test")
        root.resolve("app/src/main/AndroidManifest.xml").apply {
            parentFile.mkdirs()
            writeText("<manifest />")
        }
        root.resolve("app/src/main/java/demo/MainActivity.kt").apply {
            parentFile.mkdirs()
            writeText("package demo\nclass MainActivity\n")
        }
        root.resolve("app/src/test/java/demo/MainActivityTest.kt").apply {
            parentFile.mkdirs()
            writeText("package demo\nclass MainActivityTest\n")
        }
        root.resolve("app/build.gradle.kts").apply {
            parentFile.mkdirs()
            writeText("plugins { id(\"com.android.application\") }")
        }

        val report = KotlinProjectInspector.inspect(root)

        assertTrue(report.isGradleProject)
        assertTrue(report.isAndroidProject)
        assertTrue(report.hasGradleWrapper)
        assertTrue(report.hasWrapperProperties)
        assertEquals(listOf("app/src/main/java/demo/MainActivity.kt"), report.kotlinSourceFiles)
        assertEquals(listOf("app/src/test/java/demo/MainActivityTest.kt"), report.kotlinTestFiles)
        assertEquals(
            listOf("app/build.gradle.kts", "build.gradle.kts", "settings.gradle.kts"),
            report.gradleKotlinDslFiles.sorted()
        )
        assertEquals(listOf("demo"), report.packageNames)
        assertEquals(4, report.sourceLineCount)
    }

    @Test
    fun reportsMissingGradleWrapperAndKotlinTests() {
        val root = temporaryFolder.newFolder("incomplete")
        root.resolve("settings.gradle").writeText("rootProject.name = 'Demo'")
        root.resolve("app/src/main/java/Main.kt").apply {
            parentFile.mkdirs()
            writeText("fun main() = Unit")
        }

        val report = KotlinProjectInspector.inspect(root)

        assertTrue(report.isGradleProject)
        assertFalse(report.hasGradleWrapper)
        assertTrue(report.diagnostics.any { it.contains("wrapper script is missing") })
        assertTrue(report.diagnostics.any { it.contains("No Kotlin test source files") })
    }

    @Test
    fun excludesBuildOutputsAndNonKotlinFilesFromInventory() {
        val root = temporaryFolder.newFolder("filtered")
        root.resolve("src/main/Known.kt").apply {
            parentFile.mkdirs()
            writeText("class Known")
        }
        root.resolve("build/generated/Generated.kt").apply {
            parentFile.mkdirs()
            writeText("class Generated")
        }
        root.resolve("README.md").writeText("docs")

        val report = KotlinProjectInspector.inspect(root)

        assertEquals(listOf("src/main/Known.kt"), report.kotlinSourceFiles)
        assertEquals(1, report.totalKotlinFiles)
    }
}

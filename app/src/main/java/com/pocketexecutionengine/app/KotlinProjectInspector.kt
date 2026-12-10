package com.pocketexecutionengine.app

import java.io.File

data class KotlinProjectReport(
    val rootPath: String,
    val isGradleProject: Boolean,
    val isAndroidProject: Boolean,
    val hasGradleWrapper: Boolean,
    val hasWrapperProperties: Boolean,
    val kotlinSourceFiles: List<String>,
    val kotlinTestFiles: List<String>,
    val gradleKotlinDslFiles: List<String>,
    val sourceLineCount: Int,
    val packageNames: List<String>,
    val diagnostics: List<String>
) {
    val totalKotlinFiles: Int
        get() = kotlinSourceFiles.size + kotlinTestFiles.size + gradleKotlinDslFiles.size
}

/**
 * Read-only inventory for Kotlin and Android projects.
 *
 * It does not compile or execute project code. Real Gradle compilation and Android
 * tests are delegated to the selected build worker; this inspector gives PEE a
 * first-class understanding of Kotlin project structure before sync/build.
 */
object KotlinProjectInspector {
    private const val MAX_FILES = 5_000
    private const val MAX_SOURCE_BYTES = 20L * 1024L * 1024L
    private val excludedDirectories = setOf(
        ".git", ".gradle", ".idea", ".kotlin", "build",
        "node_modules", ".venv", "venv", "__pycache__"
    )

    fun inspect(projectRoot: File): KotlinProjectReport {
        val root = projectRoot.canonicalFile
        require(root.isDirectory) { "Kotlin project root does not exist" }
        val rootPath = root.path
        val kotlinSources = mutableListOf<String>()
        val kotlinTests = mutableListOf<String>()
        val gradleKotlinDsl = mutableListOf<String>()
        val packages = linkedSetOf<String>()
        val diagnostics = mutableListOf<String>()
        var sourceLines = 0
        var totalBytes = 0L
        var visited = 0

        fun visit(directory: File) {
            val children = directory.listFiles()
                ?: throw IllegalStateException("Could not read project directory: ${directory.name}")
            children.sortedBy { it.name }.forEach { child ->
                if (child.isDirectory) {
                    if (child.name !in excludedDirectories) visit(child)
                } else if (child.isFile) {
                    visited++
                    require(visited <= MAX_FILES) { "Project contains more than $MAX_FILES files" }
                    val canonical = child.canonicalFile
                    require(canonical.path.startsWith(rootPath + File.separator)) {
                        "Project contains a path outside its root"
                    }
                    val relative = canonical.path.substring(rootPath.length + 1)
                        .replace(File.separatorChar, '/')
                    if (relative.endsWith(".gradle.kts")) {
                        gradleKotlinDsl += relative
                    } else if (relative.endsWith(".kt")) {
                        totalBytes += canonical.length()
                        require(totalBytes <= MAX_SOURCE_BYTES) {
                            "Kotlin source files exceed the $MAX_SOURCE_BYTES-byte inspection limit"
                        }
                        val text = canonical.readText(Charsets.UTF_8)
                        sourceLines += if (text.isEmpty()) 0 else text.count { it == '\n' } +
                            if (text.endsWith("\n")) 0 else 1
                        Regex("(?m)^\\s*package\\s+([A-Za-z0-9_.]+)")
                            .findAll(text).forEach { packages += it.groupValues[1] }
                        if (relative.contains("/src/test/") ||
                            relative.contains("/src/androidTest/") ||
                            relative.startsWith("src/test/") ||
                            relative.startsWith("src/androidTest/")
                        ) {
                            kotlinTests += relative
                        } else {
                            kotlinSources += relative
                        }
                    }
                }
            }
        }
        visit(root)

        val hasSettings = File(root, "settings.gradle").isFile ||
            File(root, "settings.gradle.kts").isFile
        val hasBuild = File(root, "build.gradle").isFile ||
            File(root, "build.gradle.kts").isFile
        val hasModuleBuild = root.walkTopDown()
            .maxDepth(4)
            .any { it.isFile && (it.name == "build.gradle" || it.name == "build.gradle.kts") }
        val isGradle = hasSettings || hasBuild || hasModuleBuild
        val hasManifest = root.walkTopDown()
            .maxDepth(8)
            .any { it.isFile && it.name == "AndroidManifest.xml" }
        val gradleFiles = sequenceOf(
            File(root, "build.gradle"),
            File(root, "build.gradle.kts")
        ).filter { it.isFile }.toList()
        val declaresAndroidPlugin = gradleFiles.any { file ->
            val text = file.readText(Charsets.UTF_8)
            text.contains("com.android.application") ||
                text.contains("com.android.library")
        }
        val isAndroid = hasManifest || declaresAndroidPlugin
        val hasWrapper = File(root, "gradlew").isFile || File(root, "gradlew.bat").isFile
        val hasWrapperProperties = File(root, "gradle/wrapper/gradle-wrapper.properties").isFile

        if (!isGradle) diagnostics += "No Gradle settings or build file was found."
        if (isGradle && !hasWrapper) diagnostics += "Gradle wrapper script is missing; builds may require a compatible Gradle installation."
        if (hasWrapper && !hasWrapperProperties) diagnostics += "Gradle wrapper properties are missing."
        if (isAndroid && !hasManifest) diagnostics += "Android plugin detected, but no AndroidManifest.xml was found."
        if (kotlinSources.isEmpty() && kotlinTests.isEmpty()) diagnostics += "No .kt source files were found."
        if (kotlinTests.isEmpty() && (kotlinSources.isNotEmpty() || isGradle)) {
            diagnostics += "No Kotlin test source files were found under src/test or src/androidTest."
        }

        return KotlinProjectReport(
            rootPath = root.absolutePath,
            isGradleProject = isGradle,
            isAndroidProject = isAndroid,
            hasGradleWrapper = hasWrapper,
            hasWrapperProperties = hasWrapperProperties,
            kotlinSourceFiles = kotlinSources,
            kotlinTestFiles = kotlinTests,
            gradleKotlinDslFiles = gradleKotlinDsl,
            sourceLineCount = sourceLines,
            packageNames = packages.toList(),
            diagnostics = diagnostics
        )
    }
}

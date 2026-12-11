package com.pocketexecutionengine.app

import org.json.JSONArray
import org.json.JSONObject

/**
 * Checkpoints artifact manifest/error progress after each individual upload.
 *
 * The persistence callback runs before the next network transfer. If a later
 * upload fails, the worker can resume from the cached manifest instead of
 * repeating earlier successful transfers or re-running Python.
 */
internal class PeeLinkArtifactUploadProgress(
    initial: PeeLinkResult,
    private val persist: (PeeLinkResult) -> Unit
) {
    private var current = initial.copy(
        errors = JSONArray(initial.errors.toString()),
        artifactManifest = JSONArray(initial.artifactManifest.toString())
    )

    fun recordArtifact(entry: JSONObject) {
        val path = entry.optString("path")
        require(path.isNotBlank()) { "Artifact manifest entry must include a path" }
        val manifest = JSONArray()
        for (index in 0 until current.artifactManifest.length()) {
            val existing = current.artifactManifest.optJSONObject(index) ?: continue
            if (existing.optString("path") != path) manifest.put(JSONObject(existing.toString()))
        }
        manifest.put(JSONObject(entry.toString()))
        current = current.copy(artifactManifest = manifest)
        persist(result())
    }

    fun recordError(error: JSONObject) {
        current = current.copy(
            errors = JSONArray(current.errors.toString()).put(JSONObject(error.toString()))
        )
        persist(result())
    }

    fun uploadedBytes(): Int = (0 until current.artifactManifest.length()).sumOf { index ->
        current.artifactManifest.optJSONObject(index)?.optInt("size_bytes", 0)?.coerceAtLeast(0) ?: 0
    }

    fun result(): PeeLinkResult = current.copy(
        errors = JSONArray(current.errors.toString()),
        artifactManifest = JSONArray(current.artifactManifest.toString())
    )
}

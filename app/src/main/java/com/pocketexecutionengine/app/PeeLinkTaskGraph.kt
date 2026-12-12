package com.pocketexecutionengine.app

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

enum class PeeLinkGraphState(val wireValue: String) {
    READY("ready"),
    WAITING("waiting"),
    BLOCKED("blocked"),
    SCHEDULED("scheduled"),
    PERMISSION_WAIT("permission_wait"),
    CYCLIC("cyclic");

    companion object {
        fun fromWire(value: String): PeeLinkGraphState =
            entries.firstOrNull { it.wireValue == value }
                ?: throw IllegalArgumentException("Unknown Task graph state")
    }
}

data class PeeLinkTaskGraphNode(
    val taskId: String,
    val operationType: String,
    val priority: Int,
    val effectivePriority: Int,
    val notBefore: Instant?,
    val dependencies: List<String>,
    val state: PeeLinkGraphState
)

data class PeeLinkTaskGraphSnapshot(
    val capturedAt: Instant,
    val totalTaskCount: Int,
    val omittedTaskCount: Int,
    val nodes: List<PeeLinkTaskGraphNode>
) {
    init {
        require(totalTaskCount >= nodes.size)
        require(omittedTaskCount == totalTaskCount - nodes.size)
        require(nodes.size <= PeeLinkTaskGraphProjection.MAX_NODES)
    }

    fun toJson(): JSONObject = JSONObject()
        .put("captured_at", capturedAt.toString())
        .put("total_task_count", totalTaskCount)
        .put("omitted_task_count", omittedTaskCount)
        .put("nodes", JSONArray().apply {
            nodes.forEach { node ->
                put(
                    JSONObject()
                        .put("task_id", node.taskId)
                        .put("operation_type", node.operationType)
                        .put("priority", node.priority)
                        .put("effective_priority", node.effectivePriority)
                        .put("not_before", node.notBefore?.toString() ?: JSONObject.NULL)
                        .put("dependencies", JSONArray().apply {
                            node.dependencies.forEach { put(it) }
                        })
                        .put("state", node.state.wireValue)
                )
            }
        })

    companion object {
        fun fromJson(json: JSONObject): PeeLinkTaskGraphSnapshot {
            val nodeArray = json.getJSONArray("nodes")
            val nodes = (0 until nodeArray.length()).map { index ->
                val item = nodeArray.getJSONObject(index)
                val notBefore = item.optString("not_before")
                    .takeUnless { it.isBlank() || it == "null" }
                    ?.let(Instant::parse)
                val dependencyArray = item.optJSONArray("dependencies") ?: JSONArray()
                PeeLinkTaskGraphNode(
                    taskId = item.getString("task_id"),
                    operationType = item.getString("operation_type"),
                    priority = item.getInt("priority"),
                    effectivePriority = item.getInt("effective_priority"),
                    notBefore = notBefore,
                    dependencies = (0 until dependencyArray.length()).map(dependencyArray::getString),
                    state = PeeLinkGraphState.fromWire(item.getString("state"))
                )
            }
            return PeeLinkTaskGraphSnapshot(
                capturedAt = Instant.parse(json.getString("captured_at")),
                totalTaskCount = json.getInt("total_task_count"),
                omittedTaskCount = json.getInt("omitted_task_count"),
                nodes = nodes
            )
        }
    }
}

object PeeLinkTaskGraphProjection {
    const val MAX_NODES = 200

    private fun displayRank(state: PeeLinkGraphState): Int = when (state) {
        PeeLinkGraphState.CYCLIC -> 0
        PeeLinkGraphState.BLOCKED -> 1
        PeeLinkGraphState.WAITING -> 2
        PeeLinkGraphState.SCHEDULED -> 3
        PeeLinkGraphState.PERMISSION_WAIT -> 4
        PeeLinkGraphState.READY -> 5
    }

    fun create(
        tasks: Collection<PeeLinkTask>,
        dependencyReports: Map<String, PeeLinkDependencyReport>,
        cycleTaskIds: Set<String>,
        now: Instant,
        permissionWaitTaskIds: Set<String> = emptySet()
    ): PeeLinkTaskGraphSnapshot {
        val nodes = tasks.map { task ->
            val report = dependencyReports[task.taskId]
            val state = when {
                task.taskId in cycleTaskIds -> PeeLinkGraphState.CYCLIC
                task.notBefore?.isAfter(now) == true -> PeeLinkGraphState.SCHEDULED
                task.taskId in permissionWaitTaskIds -> PeeLinkGraphState.PERMISSION_WAIT
                report?.state == PeeLinkDependencyState.BLOCKED -> PeeLinkGraphState.BLOCKED
                report?.state == PeeLinkDependencyState.WAITING || report == null ->
                    PeeLinkGraphState.WAITING
                else -> PeeLinkGraphState.READY
            }
            PeeLinkTaskGraphNode(
                taskId = task.taskId,
                operationType = task.operationType,
                priority = task.priority,
                effectivePriority = PeeLinkTaskScheduler.effectivePriority(task, now),
                notBefore = task.notBefore,
                dependencies = (0 until task.dependsOn.length())
                    .map { index -> task.dependsOn.getString(index) },
                state = state
            )
        }.sortedWith(
            compareBy<PeeLinkTaskGraphNode> { displayRank(it.state) }
                .thenByDescending { it.effectivePriority }
                .thenBy { it.taskId }
        )
        val retained = nodes.take(MAX_NODES)
        return PeeLinkTaskGraphSnapshot(
            capturedAt = now,
            totalTaskCount = nodes.size,
            omittedTaskCount = (nodes.size - retained.size).coerceAtLeast(0),
            nodes = retained
        )
    }
}

/** Persists only bounded Task metadata needed by the local dependency dashboard. */
class PeeLinkTaskGraphStore(context: Context) {
    private val preferences: SharedPreferences =
        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun save(snapshot: PeeLinkTaskGraphSnapshot) {
        check(
            preferences.edit()
                .putString(KEY_SNAPSHOT, snapshot.toJson().toString())
                .commit()
        ) { "Could not persist PEE Link Task graph snapshot" }
    }

    @Synchronized
    fun read(): PeeLinkTaskGraphSnapshot? {
        val raw = preferences.getString(KEY_SNAPSHOT, null) ?: return null
        return try {
            PeeLinkTaskGraphSnapshot.fromJson(JSONObject(raw))
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        const val PREFERENCES_NAME = "pee_link_task_graph"
        private const val KEY_SNAPSHOT = "snapshot"
    }
}

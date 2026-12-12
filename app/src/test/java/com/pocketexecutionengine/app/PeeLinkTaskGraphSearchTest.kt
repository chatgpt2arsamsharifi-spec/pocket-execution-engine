package com.pocketexecutionengine.app

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

class PeeLinkTaskGraphSearchTest {
    private val now = Instant.parse("2026-12-12T10:00:00Z")

    private fun node(
        id: String,
        operation: String,
        state: PeeLinkGraphState,
        dependencies: List<String> = emptyList()
    ) = PeeLinkTaskGraphNode(
        taskId = id,
        operationType = operation,
        priority = 50,
        effectivePriority = 50,
        notBefore = null,
        dependencies = dependencies,
        state = state
    )

    private val nodes = listOf(
        node("task-build-0001", "run_python", PeeLinkGraphState.READY),
        node("task-test-00001", "workspace", PeeLinkGraphState.WAITING, listOf("task-build-0001")),
        node("task-blocked-01", "workspace", PeeLinkGraphState.BLOCKED),
        node("task-cycle-0001", "run_python", PeeLinkGraphState.CYCLIC),
        node("task-later-0001", "run_python", PeeLinkGraphState.SCHEDULED),
        node("task-permission1", "workspace", PeeLinkGraphState.PERMISSION_WAIT)
    )

    @Test
    fun allFilterPreservesProjectionOrder() {
        assertEquals(nodes, PeeLinkTaskGraphSearch.filter(nodes, ""))
    }

    @Test
    fun searchesTaskIdsOperationsAndDependencyIdsCaseInsensitively() {
        assertEquals(
            listOf("task-build-0001"),
            PeeLinkTaskGraphSearch.filter(nodes, "BUILD").map { it.taskId }
        )
        assertEquals(
            listOf("task-test-00001", "task-blocked-01", "task-permission1"),
            PeeLinkTaskGraphSearch.filter(nodes, "workspace").map { it.taskId }
        )
        assertEquals(
            listOf("task-test-00001"),
            PeeLinkTaskGraphSearch.filter(nodes, "TASK-BUILD-0001", PeeLinkTaskGraphFilter.WAITING)
                .map { it.taskId }
        )
    }

    @Test
    fun attentionFilterIncludesBlockedCyclicAndPermissionWaitOnly() {
        assertEquals(
            listOf("task-blocked-01", "task-cycle-0001", "task-permission1"),
            PeeLinkTaskGraphSearch.filter(nodes, "", PeeLinkTaskGraphFilter.NEEDS_ATTENTION)
                .map { it.taskId }
        )
    }

    @Test
    fun trimsQueryAndCombinesSearchWithStateFilter() {
        assertEquals(
            listOf("task-later-0001"),
            PeeLinkTaskGraphSearch.filter(nodes, "  run_python  ", PeeLinkTaskGraphFilter.SCHEDULED)
                .map { it.taskId }
        )
    }
}

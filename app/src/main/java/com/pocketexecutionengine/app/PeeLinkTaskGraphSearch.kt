package com.pocketexecutionengine.app

/** Pure local filtering for the bounded Task dashboard projection. */
enum class PeeLinkTaskGraphFilter {
    ALL,
    NEEDS_ATTENTION,
    READY,
    WAITING,
    SCHEDULED
}

object PeeLinkTaskGraphSearch {
    fun filter(
        nodes: List<PeeLinkTaskGraphNode>,
        query: String,
        filter: PeeLinkTaskGraphFilter = PeeLinkTaskGraphFilter.ALL
    ): List<PeeLinkTaskGraphNode> {
        val normalizedQuery = query.trim().lowercase()
        return nodes.filter { node ->
            val stateMatches = when (filter) {
                PeeLinkTaskGraphFilter.ALL -> true
                PeeLinkTaskGraphFilter.NEEDS_ATTENTION ->
                    node.state == PeeLinkGraphState.BLOCKED ||
                        node.state == PeeLinkGraphState.CYCLIC ||
                        node.state == PeeLinkGraphState.PERMISSION_WAIT
                PeeLinkTaskGraphFilter.READY -> node.state == PeeLinkGraphState.READY
                PeeLinkTaskGraphFilter.WAITING -> node.state == PeeLinkGraphState.WAITING
                PeeLinkTaskGraphFilter.SCHEDULED -> node.state == PeeLinkGraphState.SCHEDULED
            }
            val queryMatches = normalizedQuery.isEmpty() ||
                node.taskId.lowercase().contains(normalizedQuery) ||
                node.operationType.lowercase().contains(normalizedQuery) ||
                node.dependencies.any { it.lowercase().contains(normalizedQuery) }
            stateMatches && queryMatches
        }
    }
}

package com.pocketexecutionengine.app

/**
 * Resolves Task prerequisites without conflating "not finished yet" with
 * "finished unsuccessfully". Unknown/missing Results are deliberately pending.
 */
enum class PeeLinkDependencyState {
    READY,
    WAITING,
    BLOCKED
}

data class PeeLinkDependencyReport(
    val state: PeeLinkDependencyState,
    val waitingFor: List<String>,
    val blockedBy: List<String>
)

object PeeLinkDependencyResolver {
    /**
     * Finds every Task that participates in a directed dependency cycle.
     * Tasks that merely depend on a cycle are not included; their dependency
     * Result will become terminally failed once a cycle member is reported.
     */
    fun findCycles(tasks: Collection<PeeLinkTask>): Set<String> {
        val byId = tasks.associateBy { it.taskId }
        val state = mutableMapOf<String, Int>() // 0/unseen, 1/visiting, 2/complete
        val stack = mutableListOf<String>()
        val cycleMembers = linkedSetOf<String>()

        fun visit(taskId: String) {
            when (state[taskId] ?: 0) {
                2 -> return
                1 -> {
                    val cycleStart = stack.indexOf(taskId)
                    if (cycleStart >= 0) cycleMembers.addAll(stack.subList(cycleStart, stack.size))
                    return
                }
            }

            state[taskId] = 1
            stack += taskId
            val task = byId[taskId]
            if (task != null) {
                for (index in 0 until task.dependsOn.length()) {
                    val dependencyId = task.dependsOn.getString(index)
                    if (dependencyId in byId) visit(dependencyId)
                }
            }
            stack.removeAt(stack.lastIndex)
            state[taskId] = 2
        }

        byId.keys.sorted().forEach(::visit)
        return cycleMembers
    }

    fun resolve(
        task: PeeLinkTask,
        resultFor: (String) -> PeeLinkResult?
    ): PeeLinkDependencyReport {
        val waiting = mutableListOf<String>()
        val blocked = mutableListOf<String>()
        for (index in 0 until task.dependsOn.length()) {
            val dependencyId = task.dependsOn.getString(index)
            val result = resultFor(dependencyId)
            when {
                result == null -> waiting += dependencyId
                result.status == PeeLinkStatus.COMPLETED -> Unit
                result.status == PeeLinkStatus.CANCELLED -> blocked += dependencyId
                result.status == PeeLinkStatus.FAILED && !result.retryable -> blocked += dependencyId
                else -> waiting += dependencyId
            }
        }
        val state = when {
            blocked.isNotEmpty() -> PeeLinkDependencyState.BLOCKED
            waiting.isNotEmpty() -> PeeLinkDependencyState.WAITING
            else -> PeeLinkDependencyState.READY
        }
        return PeeLinkDependencyReport(state, waiting, blocked)
    }
}

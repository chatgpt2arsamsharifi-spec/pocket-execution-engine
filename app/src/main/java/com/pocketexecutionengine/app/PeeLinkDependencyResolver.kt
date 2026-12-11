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
    val blockedBy: List<String>,
    val blockedReason: String? = null
)

object PeeLinkDependencyResolver {

    /**
     * Finds every Task participating in a dependency cycle in the currently
     * discovered graph. Missing dependency IDs are external prerequisites and
     * are deliberately not treated as cycles.
     *
     * Iterative depth-first traversal avoids recursion depth failures when a
     * repository contains a long dependency chain.
     */
    fun findCyclicTaskIds(tasks: List<PeeLinkTask>): Set<String> {
        val byId = tasks.associateBy { it.taskId }
        val state = HashMap<String, Int>(byId.size) // 0=unseen, 1=active, 2=complete
        val path = ArrayList<String>()
        val pathIndex = HashMap<String, Int>()
        val cyclic = LinkedHashSet<String>()

        data class Frame(
            val taskId: String,
            val dependencies: List<String>,
            var nextDependency: Int = 0
        )

        val stack = java.util.ArrayDeque<Frame>()
        fun push(taskId: String) {
            state[taskId] = 1
            pathIndex[taskId] = path.size
            path += taskId
            val task = byId.getValue(taskId)
            val dependencies = (0 until task.dependsOn.length())
                .map { task.dependsOn.getString(it) }
                .filter { it in byId }
                .distinct()
            stack.addLast(Frame(taskId, dependencies))
        }

        byId.keys.sorted().forEach { root ->
            if ((state[root] ?: 0) != 0) return@forEach
            push(root)
            while (stack.isNotEmpty()) {
                val frame = stack.peekLast()
                if (frame.nextDependency >= frame.dependencies.size) {
                    stack.removeLast()
                    state[frame.taskId] = 2
                    pathIndex.remove(frame.taskId)
                    if (path.isNotEmpty() && path.last() == frame.taskId) path.removeAt(path.lastIndex)
                    continue
                }

                val dependencyId = frame.dependencies[frame.nextDependency++]
                when (state[dependencyId] ?: 0) {
                    0 -> push(dependencyId)
                    1 -> {
                        val cycleStart = pathIndex[dependencyId] ?: continue
                        for (index in cycleStart until path.size) cyclic += path[index]
                    }
                }
            }
        }
        return cyclic
    }

    fun blockedByCycle(
        report: PeeLinkDependencyReport,
        cycleDependencies: List<String>
    ): PeeLinkDependencyReport {
        val dependencies = cycleDependencies.distinct().sorted()
        require(dependencies.isNotEmpty()) { "A dependency cycle must identify at least one prerequisite" }
        return report.copy(
            state = PeeLinkDependencyState.BLOCKED,
            blockedBy = dependencies,
            blockedReason = "dependency_cycle"
        )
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

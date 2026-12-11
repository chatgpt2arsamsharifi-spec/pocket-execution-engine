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
     * Finds strongly connected Task components. Components with more than one
     * member (or a self-edge) are dependency cycles. Missing dependency IDs are
     * external prerequisites and are deliberately excluded from this graph.
     *
     * Iterative Kosaraju traversal avoids recursion depth failures on long
     * dependency chains and preserves the exact component for accurate reports.
     */
    fun findCyclicTaskComponents(tasks: List<PeeLinkTask>): Map<String, Set<String>> {
        val byId = tasks.associateBy { it.taskId }
        val adjacency = byId.mapValues { (_, task) ->
            (0 until task.dependsOn.length())
                .map { task.dependsOn.getString(it) }
                .filter { it in byId }
                .distinct()
        }
        val reverse = byId.keys.associateWith { mutableListOf<String>() }
        adjacency.forEach { (taskId, dependencies) ->
            dependencies.forEach { dependencyId -> reverse.getValue(dependencyId) += taskId }
        }

        data class Frame(val taskId: String, var nextDependency: Int = 0)
        val visited = HashSet<String>(byId.size)
        val finishOrder = ArrayList<String>(byId.size)
        val stack = java.util.ArrayDeque<Frame>()

        // First pass: iterative DFS in the original graph, recording finish order.
        byId.keys.sorted().forEach { root ->
            if (!visited.add(root)) return@forEach
            stack.addLast(Frame(root))
            while (stack.isNotEmpty()) {
                val frame = stack.peekLast()
                val dependencies = adjacency.getValue(frame.taskId)
                if (frame.nextDependency < dependencies.size) {
                    val dependencyId = dependencies[frame.nextDependency++]
                    if (visited.add(dependencyId)) stack.addLast(Frame(dependencyId))
                } else {
                    finishOrder += frame.taskId
                    stack.removeLast()
                }
            }
        }

        // Second pass: walk the reversed graph in descending finish order.
        visited.clear()
        val cyclicComponents = LinkedHashMap<String, Set<String>>()
        val componentStack = java.util.ArrayDeque<String>()
        for (root in finishOrder.asReversed()) {
            if (!visited.add(root)) continue
            val component = LinkedHashSet<String>()
            componentStack.addLast(root)
            while (componentStack.isNotEmpty()) {
                val current = componentStack.removeLast()
                component += current
                for (dependent in reverse.getValue(current)) {
                    if (visited.add(dependent)) componentStack.addLast(dependent)
                }
            }
            val isCycle = component.size > 1 ||
                adjacency.getValue(root).any { it == root }
            if (isCycle) {
                val immutableComponent = component.toSet()
                component.forEach { taskId -> cyclicComponents[taskId] = immutableComponent }
            }
        }
        return cyclicComponents
    }

    fun findCyclicTaskIds(tasks: List<PeeLinkTask>): Set<String> =
        findCyclicTaskComponents(tasks).keys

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

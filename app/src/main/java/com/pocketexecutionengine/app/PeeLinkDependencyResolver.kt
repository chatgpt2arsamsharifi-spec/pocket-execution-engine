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
        data class Frame(val taskId: String, var nextDependencyIndex: Int = 0)

        val byId = tasks.associateBy { it.taskId }
        val state = mutableMapOf<String, Int>() // 0/unseen, 1/visiting, 2/complete
        val frames = mutableListOf<Frame>()
        val cycleMembers = linkedSetOf<String>()

        for (rootId in byId.keys.sorted()) {
            if ((state[rootId] ?: 0) != 0) continue
            state[rootId] = 1
            frames += Frame(rootId)

            while (frames.isNotEmpty()) {
                val frame = frames.last()
                val dependencies = byId[frame.taskId]?.dependsOn
                var descended = false

                while (dependencies != null && frame.nextDependencyIndex < dependencies.length()) {
                    val dependencyId = dependencies.getString(frame.nextDependencyIndex++)
                    if (dependencyId !in byId) continue

                    when (state[dependencyId] ?: 0) {
                        0 -> {
                            state[dependencyId] = 1
                            frames += Frame(dependencyId)
                            descended = true
                            break
                        }
                        1 -> {
                            val cycleStart = frames.indexOfFirst { it.taskId == dependencyId }
                            if (cycleStart >= 0) {
                                frames.subList(cycleStart, frames.size)
                                    .forEach { cycleMembers += it.taskId }
                            }
                        }
                    }
                }

                if (!descended &&
                    (dependencies == null || frame.nextDependencyIndex >= dependencies.length())
                ) {
                    state[frame.taskId] = 2
                    frames.removeAt(frames.lastIndex)
                }
            }
        }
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

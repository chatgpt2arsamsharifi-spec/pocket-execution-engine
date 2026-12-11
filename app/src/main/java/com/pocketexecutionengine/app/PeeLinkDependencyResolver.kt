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

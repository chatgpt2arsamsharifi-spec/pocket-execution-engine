package com.pocketexecutionengine.app

/**
 * Orders the remote RUNNING publication ahead of the local execution journal.
 *
 * A failed GitHub write must not leave a local "execution started" marker when
 * Python has not actually been invoked. Once publication succeeds, the attempt
 * and crash journal are persisted before local execution begins.
 */
internal object PeeLinkExecutionStart {
    suspend fun begin(
        publishRunning: suspend () -> Unit,
        recordAttempt: () -> Unit,
        markExecutionStarted: () -> Unit,
        clearPendingApproval: () -> Unit
    ) {
        publishRunning()
        recordAttempt()
        markExecutionStarted()
        clearPendingApproval()
    }
}

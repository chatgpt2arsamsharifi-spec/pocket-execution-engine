package com.pocketexecutionengine.app

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PeeLinkExecutionStartTest {
    @Test
    fun publishesRunningBeforePersistingExecutionJournal() = runBlocking {
        val events = mutableListOf<String>()

        PeeLinkExecutionStart.begin(
            publishRunning = { events += "publish_running" },
            recordAttempt = { events += "record_attempt" },
            markExecutionStarted = { events += "mark_execution_started" },
            clearPendingApproval = { events += "clear_pending_approval" }
        )

        assertEquals(
            listOf(
                "publish_running",
                "record_attempt",
                "mark_execution_started",
                "clear_pending_approval"
            ),
            events
        )
    }

    @Test
    fun failedRunningPublicationDoesNotCreateAnExecutionAttempt() = runBlocking {
        val events = mutableListOf<String>()
        var failure: Throwable? = null

        try {
            PeeLinkExecutionStart.begin(
                publishRunning = {
                    events += "publish_running"
                    throw IllegalStateException("GitHub unavailable")
                },
                recordAttempt = { events += "record_attempt" },
                markExecutionStarted = { events += "mark_execution_started" },
                clearPendingApproval = { events += "clear_pending_approval" }
            )
        } catch (error: Throwable) {
            failure = error
        }

        assertTrue(failure is IllegalStateException)
        assertEquals(listOf("publish_running"), events)
    }
}

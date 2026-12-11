package com.pocketexecutionengine.app

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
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

        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                PeeLinkExecutionStart.begin(
                    publishRunning = {
                        events += "publish_running"
                        throw IllegalStateException("GitHub unavailable")
                    },
                    recordAttempt = { events += "record_attempt" },
                    markExecutionStarted = { events += "mark_execution_started" },
                    clearPendingApproval = { events += "clear_pending_approval" }
                )
            }
        }

        assertEquals(listOf("publish_running"), events)
    }
}

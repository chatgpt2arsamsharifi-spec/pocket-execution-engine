package com.pocketexecutionengine.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PeeLinkQueueActivityStoreInstrumentedTest {
    private lateinit var preferences: android.content.SharedPreferences
    private lateinit var store: PeeLinkQueueActivityStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        preferences = context.getSharedPreferences(
            PeeLinkQueueActivityStore.PREFERENCES_NAME,
            Context.MODE_PRIVATE
        )
        preferences.edit().clear().commit()
        store = PeeLinkQueueActivityStore(context)
    }

    @After
    fun tearDown() {
        preferences.edit().clear().commit()
    }

    @Test
    fun retainsLifecycleTransitionsAndDeduplicatesRepeatedPollingStates() {
        store.record("task-history-0001", "queued", "Task discovered")
        store.record("task-history-0001", "queued", "Task discovered")
        store.record("task-history-0001", "claimed", "Claim owned by this device")
        store.record("task-history-0001", "running", "Execution started")

        val events = store.recent()
        assertEquals(3, events.size)
        assertEquals(listOf("running", "claimed", "queued"), events.map { it.status })
        assertEquals(3, events.map { it.eventId }.distinct().size)

        val restored = PeeLinkQueueActivityStore(
            ApplicationProvider.getApplicationContext()
        ).recent()
        assertEquals(events, restored)
    }

    @Test
    fun keepsOnlyTheNewestOneHundredEvents() {
        repeat(105) { index ->
            val taskId = "task-history-" + index.toString().padStart(4, '0')
            store.record(taskId, "queued", "Task $index discovered")
        }

        val events = store.recent()
        assertEquals(PeeLinkQueueActivityStore.MAX_ENTRIES, events.size)
        assertEquals("task-history-0104", events.first().taskId)
        assertEquals("task-history-0005", events.last().taskId)
        assertNotEquals(events.first().eventId, events.last().eventId)
        assertTrue(events.zipWithNext().all { (newer, older) ->
            !newer.updatedAt.isBefore(older.updatedAt)
        })
    }
}

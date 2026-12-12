package com.pocketexecutionengine.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant

@RunWith(AndroidJUnit4::class)
class PeeLinkTaskGraphStoreInstrumentedTest {
    private lateinit var preferences: android.content.SharedPreferences
    private lateinit var store: PeeLinkTaskGraphStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        preferences = context.getSharedPreferences(
            PeeLinkTaskGraphStore.PREFERENCES_NAME,
            Context.MODE_PRIVATE
        )
        preferences.edit().clear().commit()
        store = PeeLinkTaskGraphStore(context)
    }

    @After
    fun tearDown() {
        preferences.edit().clear().commit()
    }

    @Test
    fun persistsGraphSnapshotAcrossStoreInstances() {
        val now = Instant.parse("2026-12-12T00:00:00Z")
        val node = PeeLinkTaskGraphNode(
            taskId = "task-graph-store-01",
            operationType = "workspace",
            priority = 75,
            effectivePriority = 80,
            notBefore = null,
            dependencies = listOf("task-parent-0001"),
            state = PeeLinkGraphState.WAITING
        )
        val snapshot = PeeLinkTaskGraphSnapshot(
            capturedAt = now,
            totalTaskCount = 1,
            omittedTaskCount = 0,
            nodes = listOf(node)
        )

        store.save(snapshot)
        val restored = PeeLinkTaskGraphStore(
            ApplicationProvider.getApplicationContext()
        ).read()

        assertNotNull(restored)
        assertEquals(snapshot, restored)
    }
}

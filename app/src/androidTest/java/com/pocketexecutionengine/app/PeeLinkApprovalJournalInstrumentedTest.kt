package com.pocketexecutionengine.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PeeLinkApprovalJournalInstrumentedTest {
    private lateinit var preferences: android.content.SharedPreferences

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        preferences = context.getSharedPreferences("pee_link_task_ledger", Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
    }

    @After
    fun tearDown() {
        preferences.edit().clear().commit()
    }

    @Test
    fun consumedApprovalJournalSurvivesLedgerRecreationAndIsTaskScoped() {
        val firstInstance = SharedPreferencesPeeLinkTaskLedger(preferences)
        firstInstance.markPendingApprovedRerun("idem-00000001", "task-00000001")

        val recreatedInstance = SharedPreferencesPeeLinkTaskLedger(preferences)
        assertTrue(recreatedInstance.hasPendingApprovedRerun("idem-00000001", "task-00000001"))
        assertFalse(recreatedInstance.hasPendingApprovedRerun("idem-00000001", "task-00000002"))

        recreatedInstance.markExecutionStarted("idem-00000001")
        recreatedInstance.clearPendingApprovedRerun("idem-00000001", "task-00000001")

        val afterStart = SharedPreferencesPeeLinkTaskLedger(preferences)
        assertTrue(afterStart.isExecutionInProgress("idem-00000001"))
        assertFalse(afterStart.hasPendingApprovedRerun("idem-00000001", "task-00000001"))
    }
}

package com.pocketexecutionengine.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PeeLinkTaskLedgerInstrumentedTest {
    private lateinit var preferences: android.content.SharedPreferences
    private lateinit var ledger: SharedPreferencesPeeLinkTaskLedger

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        preferences = context.getSharedPreferences("pee_link_task_ledger_test", Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
        ledger = SharedPreferencesPeeLinkTaskLedger(preferences)
    }

    @After
    fun tearDown() {
        preferences.edit().clear().commit()
    }

    @Test
    fun transportFailureCanRollBackOnlyTheUnexecutedAttempt() {
        val key = "idem-input-0001"

        ledger.recordExecutionAttempt(key)
        ledger.recordExecutionAttempt(key)
        assertEquals(2, ledger.executionAttempts(key))

        ledger.rollbackExecutionAttempt(key)
        assertEquals(1, ledger.executionAttempts(key))

        ledger.rollbackExecutionAttempt(key)
        ledger.rollbackExecutionAttempt(key)
        assertEquals(0, ledger.executionAttempts(key))
    }
}

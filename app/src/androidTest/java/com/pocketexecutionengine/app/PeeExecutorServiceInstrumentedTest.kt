package com.pocketexecutionengine.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PeeExecutorServiceInstrumentedTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun executesPythonThroughSecondaryProcessService() = runBlocking(Dispatchers.IO) {
        val result = JSONObject(
            PeeExecutorClient.execute(context, "print(6 * 7)", timeoutSeconds = 10)
        )

        assertEquals(0, result.getInt("exit_code"))
        assertEquals("42", result.getString("stdout").trim())
    }

    @Test
    fun hardDeadlineKillsUnresponsiveProcessAndNextRequestRestartsIt() = runBlocking(Dispatchers.IO) {
        val warmup = JSONObject(
            PeeExecutorClient.execute(context, "print('executor-ready')", timeoutSeconds = 15)
        )
        assertEquals(0, warmup.getInt("exit_code"))

        val timedOut = JSONObject(
            PeeExecutorClient.execute(
                context,
                "import sys\nsys.settrace(None)\nwhile True:\n    pass",
                timeoutSeconds = 1
            )
        )
        assertEquals(1, timedOut.getInt("exit_code"))
        assertEquals("TimeoutError", timedOut.getJSONObject("error").getString("type"))

        val restarted = JSONObject(
            PeeExecutorClient.execute(context, "print('executor-restarted')", timeoutSeconds = 10)
        )
        assertEquals(0, restarted.getInt("exit_code"))
        assertTrue(restarted.getString("stdout").contains("executor-restarted"))
    }
}

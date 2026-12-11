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

        assertEquals("Executor response: $result", 0, result.getInt("exit_code"))
        assertEquals("42", result.getString("stdout").trim())
    }

    @Test
    fun oneSessionPreservesPythonNamespaceAcrossSteps() = runBlocking(Dispatchers.IO) {
        val session = PeeExecutorClient.openSession(context)
        try {
            val first = JSONObject(session.execute("pee_session_value = 41", timeoutSeconds = 10))
            assertEquals("First step response: $first", 0, first.getInt("exit_code"))

            val second = JSONObject(session.execute("print(pee_session_value + 1)", timeoutSeconds = 10))
            assertEquals("Second step response: $second", 0, second.getInt("exit_code"))
            assertEquals("42", second.getString("stdout").trim())
        } finally {
            session.close()
        }
    }

    @Test
    fun hardDeadlineKillsUnresponsiveProcessAndNextRequestRestartsIt() = runBlocking(Dispatchers.IO) {
        val warmup = JSONObject(
            PeeExecutorClient.execute(context, "print('executor-ready')", timeoutSeconds = 15)
        )
        assertEquals("Warmup response: $warmup", 0, warmup.getInt("exit_code"))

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
        assertEquals("Restart response: $restarted", 0, restarted.getInt("exit_code"))
        assertTrue(restarted.getString("stdout").contains("executor-restarted"))
    }
}

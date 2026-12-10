package com.pocketexecutionengine.app

import org.junit.Assert.assertEquals
import org.junit.Test

class ExampleUnitTest {
    @Test
    fun packageName_isStable() {
        assertEquals("com.pocketexecutionengine.app", BuildConfig.APPLICATION_ID)
    }
}

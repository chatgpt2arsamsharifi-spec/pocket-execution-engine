package com.pocketexecutionengine.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class PeeLinkExecutionBudgetTest {
    @Test
    fun budgetStartsUnexpiredAndReportsRemainingTime() {
        val clock = AtomicLong(1_000_000L)
        val budget = PeeLinkExecutionBudget(7_000) { clock.get() }

        assertFalse(budget.isExpired())
        assertEquals(7_000L, budget.remainingMillis())
    }

    @Test
    fun budgetExpiresAtDeadlineUsingMonotonicTime() {
        val clock = AtomicLong(5_000_000L)
        val budget = PeeLinkExecutionBudget(2_000) { clock.get() }

        clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(1_999))
        assertFalse(budget.isExpired())
        assertEquals(1L, budget.remainingMillis())

        clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(1))
        assertTrue(budget.isExpired())
        assertEquals(0L, budget.remainingMillis())
    }

    @Test
    fun budgetDoesNotDependOnWallClockChanges() {
        val clock = AtomicLong(0L)
        val budget = PeeLinkExecutionBudget(1_000) { clock.get() }

        // Only the monotonic clock advances; wall-clock changes are irrelevant.
        clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(1_000))
        assertTrue(budget.isExpired())
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonPositiveBudget() {
        PeeLinkExecutionBudget(0)
    }
}

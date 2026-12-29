package com.phoneonly.core

import org.junit.Assert.*
import org.junit.Test

class FiveStepsTest {
    @Test fun fifthSubmissionMaySucceed() {
        val budget = Steps()
        repeat(4) { assertTrue(budget.begin()); budget.finish(Outcome.Changed) }
        assertTrue(budget.begin())
        budget.finish(Outcome.Verified)
        assertEquals("success",budget.terminal)
        assertFalse(budget.begin())
    }
    @Test fun noSixthActionEvenIfDisplayIsCorrect() {
        val b = Steps()
        repeat(5) { assertTrue(b.begin()); b.finish(if(it == 1) Outcome.Retry else Outcome.Changed) }
        assertFalse(b.begin())
        assertEquals("limit",b.terminal)
    }
    @Test fun twoFailuresAndLateCallbacks() {
        val b = Steps()
        repeat(2) {
            assertTrue(b.begin())
            assertFalse(b.begin())
            b.finish(Outcome.Retry)
        }
        assertEquals("failed",b.terminal)
        assertFalse(b.begin())
        assertEquals(2,b.count)
    }
}

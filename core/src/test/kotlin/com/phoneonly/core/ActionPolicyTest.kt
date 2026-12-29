package com.phoneonly.core

import org.junit.Assert.*
import org.junit.Test

class ActionPolicyTest {
    private val all = listOf(Action.Click("1"),Action.Type("1","x"),Action.Swipe("down","short"),
        Action.Back, Action.Wait(500),Action.Submit("1"))
    private val ready = ContextCheck(true,mapOf("1" to Target(true,true,Risk.Safe)),true,true,true,true)
    @Test fun sixActionsRejectMissingOrStaleInputs() {
        for (action in all) {
            assertEquals(Permit.Execute,ActionPolicy.permit(action,ready))
            assertEquals(Permit.Replan,ActionPolicy.permit(action,ContextCheck(true,emptyMap())))
            assertEquals(Permit.Stop,ActionPolicy.permit(action,ready.copy(current=false)))
        }
    }
    @Test fun unknownAndHighRiskNeverRunUnchecked() {
        for (risk in Risk.entries.filter { it != Risk.Safe }) {
            val context = ready.copy(nodes=mapOf("1" to Target(true,true,risk)))
            assertNotEquals(Permit.Execute,ActionPolicy.permit(Action.Click("1"),context))
            assertNotEquals(Permit.Execute,ActionPolicy.permit(Action.Type("1","x"),context))
            assertEquals(if (risk == Risk.Unknown) Permit.Stop else Permit.Execute,
                ActionPolicy.permit(Action.Click("1"),context,confirmed=true))
        }
    }
    @Test fun failedEffectsCannotSkipToNextStep() {
        for (action in all) {
            val budget = Steps()
            repeat(2) {
                assertTrue(budget.begin())
                assertEquals(Permit.Execute,ActionPolicy.permit(action,ready))
                budget.finish(Outcome.Retry)
            }
            assertFalse(budget.begin())
            assertEquals("failed",budget.terminal)
        }
    }
    @Test fun retryWithFreshSnapshotAndSubmit() {
        val b = Steps()
        val effects = listOf(Outcome.Retry,Outcome.Changed,Outcome.Verified)
        for (effect in effects) {
            assertTrue(b.begin())
            b.finish(effect)
        }
        assertEquals(3,b.count)
        assertEquals("success",b.terminal)
    }
}

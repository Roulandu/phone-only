package com.phoneonly.gui

import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import com.phoneonly.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.TimeUnit

/** Test-only views. The calculator service never acquires global navigation permissions. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class InteractiveFixtureTest {
    private val actions = listOf(Action.Click("7"), Action.Type("8","local"),
        Action.Swipe("up","short"), Action.Back, Action.Wait(100), Action.Submit("7"))

    private class Fixture {
        val steps = Steps()
        private val context = RuntimeEnvironment.getApplication()
        private val display = TextView(context)
        private val input = EditText(context)
        private val button = Button(context)
        private val page = TextView(context).apply { text = "detail" }
        private val nodes = mapOf("7" to Target(true,risk=Risk.Safe),
            "8" to Target(true,editable=true,risk=Risk.Safe))

        fun attempt(action: Action, missing: Boolean = false, frozen: Boolean = false): Outcome {
            check(steps.begin())
            val state = if (missing) ContextCheck(true,emptyMap())
                else ContextCheck(true,nodes,true,true,true,display.text.isNotEmpty())
            val result = when (ActionPolicy.permit(action,state)) {
                Permit.Replan -> Outcome.Retry
                Permit.Confirm, Permit.Stop -> Outcome.Abort
                Permit.Execute -> when (action) {
                    is Action.Click -> {
                        button.setOnClickListener { if (!frozen) display.text = "7" }
                        button.performClick()
                        changed(display.text.toString() == action.target)
                    }
                    is Action.Type -> {
                        if (!frozen) input.setText(action.text)
                        changed(input.text.toString() == action.text)
                    }
                    is Action.Swipe -> {
                        val old = page.scrollY
                        if (!frozen) page.scrollBy(0,40)
                        changed(page.scrollY > old)
                    }
                    Action.Back -> {
                        if (!frozen) page.text = "list"
                        changed(page.text == "list")
                    }
                    is Action.Wait -> {
                        if (!frozen) Handler(Looper.getMainLooper()).postDelayed({ page.text = "ready" },90)
                        shadowOf(Looper.getMainLooper()).idleFor(action.ms.toLong(),TimeUnit.MILLISECONDS)
                        changed(page.text == "ready")
                    }
                    is Action.Submit -> if (display.text.toString() == action.result)
                        Outcome.Verified else Outcome.Abort
                }
            }
            steps.finish(result)
            return result
        }

        private fun changed(ok: Boolean) = if (ok) Outcome.Changed else Outcome.Retry
    }

    @Test fun missingTargetOrCapabilityConsumesAttempts() {
        for (action in actions) {
            val ui = Fixture()
            repeat(2) { assertEquals(Outcome.Retry,ui.attempt(action,missing=true)) }
            assertEquals("failed",ui.steps.terminal)
            assertFalse(ui.steps.begin())
        }
        val readOnly = ContextCheck(true,mapOf("8" to Target(true,risk=Risk.Safe)))
        assertEquals(Permit.Replan,ActionPolicy.permit(actions[1],readOnly))
    }

    @Test fun stalledViewsCannotAdvanceAndWrongSubmissionStops() {
        for (action in actions.dropLast(1)) {
            val ui = Fixture()
            repeat(2) { assertEquals(Outcome.Retry,ui.attempt(action,frozen=true)) }
            assertEquals("failed",ui.steps.terminal)
            assertEquals(Outcome.Changed,Fixture().attempt(action))
        }
        val ui = Fixture()
        assertEquals(Outcome.Changed,ui.attempt(actions.first()))
        assertEquals(Outcome.Abort,ui.attempt(Action.Submit("8")))
        assertEquals("blocked",ui.steps.terminal)
    }

    @Test fun retryThenSubmitDisplayedNumberInThreeAttempts() {
        val ui = Fixture()
        assertEquals(Outcome.Retry,ui.attempt(Action.Click("7"),frozen=true))
        assertEquals(Outcome.Changed,ui.attempt(Action.Click("7")))
        assertEquals(Outcome.Verified,ui.attempt(Action.Submit("7")))
        assertEquals(3,ui.steps.count)
        assertEquals("success",ui.steps.terminal)
        assertFalse(ui.steps.begin())
    }

    @Test fun serviceInterruptAndLossInvalidateTheSession() {
        val controller = Robolectric.buildService(CalculatorAccess::class.java).create()
        val service = controller.get()
        var losses = 0
        try {
            CalculatorAccess.onLoss = { losses++ }
            ReflectionHelpers.callInstanceMethod<Unit>(service,"onServiceConnected")
            assertSame(service,CalculatorAccess.active)
            service.onInterrupt()
            assertEquals(1,losses)
            controller.destroy()
            assertNull(CalculatorAccess.active)
            assertEquals(2,losses)
            assertNull(ScreenPerceptor(service).read())
        } finally {
            CalculatorAccess.onLoss = null
        }
    }
}

package com.phoneonly.gui

import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class AccessTest {
    @Test fun noWindowNoAction() {
        val service = Robolectric.buildService(CalculatorAccess::class.java).create().get()
        val panel = Panel(4,"","",listOf("1","C"))
        val scope = LocalSurface(service,"test")
        val frame = com.phoneonly.core.UiFrame(1,1,listOf(
            com.phoneonly.core.Control(com.phoneonly.core.Role.Item,"MINT1")))
        assertNull(scope.read(1))
        assertFalse(scope.dispatch(frame,com.phoneonly.core.Action.Click("101")))
        assertNull(ScreenPerceptor(service).read())
        assertFalse(ActionExecutor(service).press(panel,"1"))
        assertFalse(ActionExecutor(service).press(panel,"C"))
        assertFalse(ActionExecutor(service).press(panel,"4"))
    }
}

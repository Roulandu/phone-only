package com.phoneonly.gui

import android.view.accessibility.AccessibilityNodeInfo

class ActionExecutor(private val service: CalculatorAccess) {
    // A new root is mandatory after inference. Never reuse a node obtained before decoding.
    fun press(expected: Panel, key: String): Boolean {
        if (key !in expected.keys || key == "C") return false
        return dispatch(expected,key)
    }

    // Requested preparation only. Clears the current expression, never calculator history.
    fun reset(expected: Panel): Boolean = dispatch(expected,"C")

    private fun dispatch(expected: Panel, key: String): Boolean {
        val root = service.target() ?: return false
        if (ScreenPerceptor(service).read(root) != expected) return false
        val node = root.unique(ids[key] ?: return false) ?: return false
        if (!node.refresh() || !node.isEnabled || !node.isVisibleToUser || !node.isClickable) return false
        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }
}

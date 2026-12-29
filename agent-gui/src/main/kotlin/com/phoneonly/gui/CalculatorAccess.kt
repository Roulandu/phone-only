package com.phoneonly.gui

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

const val CALCULATOR = "com.hihonor.calculator"

class CalculatorAccess : AccessibilityService() {
    companion object {
        @Volatile var active: CalculatorAccess? = null
            private set
        var onLoss: (() -> Unit)? = null
    }

    override fun onServiceConnected() { active = this }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() { onLoss?.invoke() }
    override fun onDestroy() {
        if (active === this) {
            active = null
            onLoss?.invoke()
        }
        super.onDestroy()
    }

    internal fun target(): AccessibilityNodeInfo? {
        if (active !== this || getSystemService(KeyguardManager::class.java).isKeyguardLocked) return null
        return rootInActiveWindow?.takeIf { it.packageName?.toString() == CALCULATOR && it.isVisibleToUser }
    }
}

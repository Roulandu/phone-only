package com.phoneonly.gui

import android.view.accessibility.AccessibilityNodeInfo

data class Panel(val window: Int, val expression: String, val result: String, val keys: List<String>)

internal val ids = (0..9).associate { it.toString() to "digit_$it" } +
    mapOf("×" to "op_mul", "=" to "eq", "C" to "op_clr")

internal fun AccessibilityNodeInfo.unique(id: String) =
    findAccessibilityNodeInfosByViewId("$CALCULATOR:id/$id").singleOrNull {
        it.isVisibleToUser && it.packageName?.toString() == CALCULATOR && it.windowId == windowId
    }

class ScreenPerceptor(private val service: CalculatorAccess) {
    fun read(): Panel? = service.target()?.let { read(it) }

    internal fun read(root: AccessibilityNodeInfo): Panel? {
        val formula = root.unique("formula") ?: return null
        val result = root.unique("result")
        val expression = clean(formula.text) ?: return null
        val display = clean(result?.text) ?: return null
        val keys = ids.filter { (_,id) ->
            root.unique(id)?.let { it.isEnabled && it.isClickable } == true
        }.keys.toList()
        return Panel(root.windowId, expression, display, keys)
    }

    private fun clean(value: CharSequence?): String? = value?.toString().orEmpty()
        .replace(" ","").replace("乘以","×").replace("乘","×").replace("等于","=").replace('*','×').replace('x','×').replace('−','-')
        .takeIf { it.length <= 32 && it.all { c -> c in "0123456789×=+÷-.,%" } }
}

package com.phoneonly.gui

import android.app.KeyguardManager
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo as Node
import com.phoneonly.core.*

/** Only app-owned, explicitly marked controls. Do not cache platform nodes across inference. */
class LocalSurface(private val service: CalculatorAccess, private val session: String) {
    private val pkg = service.packageName
    private data class ViewState(val frame: UiFrame, val controls: List<Node>)

    private fun Node.safe(window: Int) = packageName?.toString()==pkg && windowId==window &&
        isVisibleToUser && isEnabled && !isPassword

    private fun inspect(step: Int): ViewState? {
        if (CalculatorAccess.active !== service || service.getSystemService(KeyguardManager::class.java).isKeyguardLocked)
            return null
        val top = service.rootInActiveWindow ?: return null
        val w = top.windowId
        if (w<0 || !top.safe(w)) return null
        val root = top.findAccessibilityNodeInfosByViewId("$pkg:id/task_scope").singleOrNull() ?: return null
        if (!root.safe(w) || root.contentDescription?.toString()!=session) return null
        val nodes = mutableListOf<Node>()
        val data = mutableListOf<Control>()
        for (role in Role.entries) {
            val id = "$pkg:id/task_"+role.name.lowercase()
            for (node in root.findAccessibilityNodeInfosByViewId(id)) {
                if (!node.safe(w) || node.viewIdResourceName!=id) continue
                val control = describe(role,node) ?: continue
                if (nodes.size>=32) return null
                nodes += node
                data += control
            }
        }
        if (nodes.isEmpty()) return null
        if (data.any { it.role==Role.Field } && data.none { it.role==Role.Option }) return null
        return ViewState(UiFrame(w,step,data),nodes)
    }

    private fun describe(role: Role, node: Node): Control? {
        val label = when (role) {
            Role.Item, Role.Title, Role.Field, Role.Value, Role.Option -> node.text?.toString().orEmpty()
            else -> ""
        }
        val required = when (role) {
            Role.Field -> if (!node.isEditable) return null else Node.ACTION_SET_TEXT
            Role.Item, Role.Back -> if (!node.isClickable) return null else Node.ACTION_CLICK
            Role.Scroll -> Node.ACTION_SCROLL_FORWARD
            else -> null
        }
        if (required != null && node.actionList.none { it.id==required }) return null
        return Control(role,label)
    }

    fun read(step: Int): UiFrame? = inspect(step)?.frame

    fun dispatch(before: UiFrame, action: Action): Boolean {
        if (!before.allows(action)) return false
        val state = inspect(before.step) ?: return false
        if (before != state.frame) return false
        val control = when (action) {
            is Action.Click -> before.targets[action.target]
            is Action.Type -> before.targets[action.target]
            Action.Back -> before.nodes.singleOrNull { it.role==Role.Back }
            is Action.Swipe -> before.nodes.singleOrNull { it.role==Role.Scroll }
            else -> null
        } ?: return false
        val node = state.controls[before.nodes.indexOf(control)]
        if (!node.refresh() || !node.safe(before.window) ||
            node.viewIdResourceName!="$pkg:id/task_"+control.role.name.lowercase()) return false
        return applyTo(node,control,action)
    }

    private fun applyTo(node: Node, control: Control, action: Action): Boolean {
        return when (action) {
            is Action.Type -> node.isEditable && node.text.isNullOrEmpty() &&
                node.performAction(Node.ACTION_SET_TEXT,Bundle().apply {
                    putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,action.text)
                })
            is Action.Click -> node.isClickable && node.text?.toString()==control.label &&
                node.performAction(Node.ACTION_CLICK)
            Action.Back -> node.isClickable && node.performAction(Node.ACTION_CLICK)
            is Action.Swipe -> node.isScrollable && node.performAction(Node.ACTION_SCROLL_FORWARD)
            else -> false
        }
    }
}

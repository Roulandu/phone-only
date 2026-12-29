package com.phoneonly.core

enum class Risk { Safe, Payment, Destructive, Communication, Permission, Unknown }
enum class Permit { Execute, Confirm, Replan, Stop }

data class Target(val enabled: Boolean, val editable: Boolean = false, val risk: Risk = Risk.Unknown)
data class ContextCheck(
    val current: Boolean, val nodes: Map<String, Target>,
    val canScroll: Boolean = false, val canReturn: Boolean = false,
    val loading: Boolean = false, val resultReady: Boolean = false
)

/** No execution without a current snapshot. Confirmation must bind to a single action. */
object ActionPolicy {
    fun permit(action: Action, check: ContextCheck, confirmed: Boolean = false): Permit {
        if (!check.current) return Permit.Stop
        val id = when (action) {
            is Action.Click -> action.target
            is Action.Type -> action.target
            else -> null
        }
        if (id != null) {
            val node = check.nodes[id] ?: return Permit.Replan
            if (!node.enabled || action is Action.Type && !node.editable) return Permit.Replan
            if (node.risk == Risk.Unknown) return Permit.Stop
            if (node.risk != Risk.Safe && !confirmed) return Permit.Confirm
            return Permit.Execute
        }
        val valid = when (action) {
            is Action.Swipe -> check.canScroll
            Action.Back -> check.canReturn
            is Action.Wait -> check.loading && action.ms in 1..5000
            is Action.Submit -> check.resultReady && action.result.isNotBlank()
            else -> false
        }
        return if (valid) Permit.Execute else Permit.Replan
    }
}

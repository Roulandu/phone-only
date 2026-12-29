package com.phoneonly.core

sealed interface Action {
    data class Click(val target: String): Action
    data class Type(val target: String, val text: String): Action
    data class Swipe(val direction: String, val distance: String): Action
    data object Back: Action
    data class Wait(val ms: Int): Action
    data class Submit(val result: String): Action
}

/** Read only canonical action.v1 after the exact grammar-compatible format check. */
fun parseAction(json: String): Action? {
    if (AgentPlanner.checkAction(json) != null) return null
    fun field(name: String) = json.substringAfter("\"$name\":\"").substringBefore('"')
    return when (field("action")) {
        "click" -> Action.Click(field("target"))
        "type" -> Action.Type(field("target"),field("text"))
        "swipe" -> Action.Swipe(field("direction"),field("distance"))
        "back" -> Action.Back
        "wait" -> Action.Wait(json.substringAfter("\"ms\":").dropLast(1).toInt())
        "submit" -> Action.Submit(field("result"))
        else -> null
    }
}

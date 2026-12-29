package com.phoneonly.core

import com.phoneonly.engine.GrammarSpec

enum class Role { Field, Item, Scroll, Back, Loading, Title, Value, Option }

data class Control(val role: Role, val label: String = "") {
    init {
        val valid = when (role) {
            Role.Field -> "[A-Z]{0,8}"
            Role.Option -> "[A-Z]{1,8}"
            Role.Item, Role.Title -> "[A-Z0-9]{1,16}"
            Role.Value -> "[0-9]{1,6}"
            else -> ""
        }
        require(label.matches(Regex(valid)))
    }
}

/** Public, non-sensitive controls from one approved surface. IDs expire after every attempt. */
data class UiFrame(val window: Int, val step: Int, val nodes: List<Control>) {
    init {
        require(window >= 0 && step in 1..5 && nodes.size in 1..32)
        require(nodes.distinct().size == nodes.size)
        val unique = nodes.filter { it.role != Role.Item && it.role != Role.Option }
        require(unique.distinctBy { it.role }.size == unique.size)
    }

    val targets = nodes.mapIndexed { i,n -> (step*100+i+1).toString() to n }.toMap()
    fun label(role: Role) = nodes.singleOrNull { it.role==role }?.label
    private fun has(role: Role) = label(role)!=null
    private val buttons = targets.filterValues { it.role == Role.Item }
    private val options = nodes.filter { it.role==Role.Option }.map { it.label }.toSet()
    private val fields = targets.filterValues { it.role == Role.Field && it.label.isEmpty() }
    private val context = ContextCheck(true,(buttons+fields).mapValues {
        Target(true,it.value.role==Role.Field,Risk.Safe)
    },has(Role.Scroll),has(Role.Back),has(Role.Loading),has(Role.Value))

    fun sameSurface(other: UiFrame) = window==other.window && nodes==other.nodes

    fun allows(action: Action): Boolean {
        if (ActionPolicy.permit(action,context)!=Permit.Execute) return false
        return when (action) {
            is Action.Type -> action.target in fields && action.text.matches(Regex("[A-Z]{1,8}")) &&
                (options.isEmpty() || action.text in options)
            is Action.Click -> action.target in buttons
            is Action.Swipe -> action.direction=="up" && action.distance=="medium"
            is Action.Wait -> action.ms in setOf(1500,2000)
            Action.Back, is Action.Submit -> true
        }
    }

    // Reject a mismatched selection. Never rewrite the choice or dispatch a substitute.
    fun matchesRequest(action: Action, goal: String): Boolean = allows(action) && when (action) {
        is Action.Type -> action.text==goal.dropLast(1)
        is Action.Click -> buttons[action.target]?.label==goal
        else -> true
    }

    fun effect(action: Action, after: UiFrame): Boolean {
        if (!allows(action) || after.window!=window || step!=after.step) return false
        if (action is Action.Submit) return this==after && label(Role.Value)==action.result
        if (sameSurface(after)) return false
        return when (action) {
            is Action.Click -> after.label(Role.Title)==buttons[action.target]?.label &&
                (after.has(Role.Back) || after.has(Role.Loading) || after.has(Role.Value))
            is Action.Type -> after.label(Role.Field)==action.text && after.buttons.isNotEmpty() &&
                after.buttons.values.all { it.label.startsWith(action.text) }
            is Action.Swipe -> after.buttons.values.any { it !in buttons.values }
            is Action.Wait -> !after.has(Role.Loading) && after.has(Role.Value) && after.label(Role.Title)==label(Role.Title)
            Action.Back -> !after.has(Role.Back) && after.has(Role.Value) && after.label(Role.Title)==label(Role.Title)
            is Action.Submit -> false
        }
    }

    fun prompt(goal: String, retry: Boolean): String {
        require(goal.matches(Regex("[A-Z]{1,8}[0-9]")))
        val lines = buttons.entries.joinToString("\n") { (id,node) -> node.label+" -> "+id }
        val task = when {
            has(Role.Value) -> "Read the displayed code: "+label(Role.Value)+". Submit this number."
            has(Role.Back) -> "Detail open. Return to the previous page to see the saved code."
            has(Role.Loading) -> "Loading. Wait for the displayed code."
            fields.isNotEmpty() -> "Input field "+fields.keys.single()+". Available groups: "+options.joinToString(", ")+
                ". Copy the Group field of the user request exactly. Do not include the item number.\n"+
                "User request: Group="+goal.dropLast(1)+", Item="+goal.last()+".\nGroup ->"
            else -> "Find "+goal+". Copy its button ID. If absent, swipe up.\n"+lines+"\n"+goal+" ->"
        }
        return AgentPlanner.prompt((if (retry) "Last attempt failed. Recheck the current screen.\n" else "")+task)
    }

    // Narrow action.v1 by available capabilities only. Never use the goal as a grammar rule.
    fun grammar(): GrammarSpec {
        val choices = buildList {
            if (buttons.isNotEmpty()) add("click")
            if (fields.isNotEmpty()) add("type")
            if (context.canScroll) add("swipe")
            if (context.canReturn) add("back")
            if (context.loading) add("wait")
            if (context.resultReady) add("submit")
        }
        require(choices.isNotEmpty())
        fun ids(keys: Set<String>) = keys.joinToString(" | ") { "\"\\\""+it+"\\\"\"" }
        val base = AgentPlanner.grammar()
        return base.copy(gbnf=base.gbnf.lines().joinToString("\n") { line ->
            when (line.substringBefore(" ::=")) {
                "root" -> line.replace("click | type | swipe | back | wait | submit",choices.joinToString(" | "))
                "target" -> if (buttons.isEmpty()) line else "target ::= "+ids(buttons.keys)
                "type" -> if (fields.isEmpty()) line else line.replace(" target "," ("+ids(fields.keys)+") ")
                    .removeSuffix("text") + (if (options.isEmpty()) freeInput else "("+ids(options)+")")
                "text" -> "text ::= \"\\\"\" [0-9]{1,6} \"\\\"\""
                "swipe" -> """swipe ::= "\"swipe\",\"direction\":\"up\",\"distance\":\"medium\"""""
                "wait" -> """wait ::= "\"wait\",\"ms\":" ("1500" | "2000")"""
                else -> line
            }
        })
    }

    private val freeInput = "\"\\\"\" [A-Z]{1,8} \"\\\"\""
}

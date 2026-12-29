package com.phoneonly.core

import com.phoneonly.engine.GrammarSpec

data class Board(val expression: String, val result: String, val keys: List<String>, val step: Int) {
    val targets = keys.filter { it.matches(Regex("[0-9×=]")) }
        .associateBy { key -> (step*100 + "0123456789×=".indexOf(key)).toString() }
}

class Calculator(val goal: String) {
    init { require(goal.matches(Regex("[1-9]×[1-9]"))) }
    var trace = ""
        private set
    var lastError = ""

    fun prompt(board: Board): String {
        val text = when {
            trace.endsWith("=") -> "Read the calculator result: ${board.result}. Submit this number."
            numeric(board) -> {
                val field = if (board.expression.contains('×')) "B" else "A"
                val prefix = board.step.toString()+"0"
                val data = "A=${goal.first()}, B=${goal.last()}"
                """Read the value of $field from the record. Append it to $prefix.
Record: A=3, B=5. A -> {"action":"click","target":"${prefix}3"}
Record: A=8, B=6. B -> {"action":"click","target":"${prefix}6"}
Record: $data. $field ->"""
            }
            else -> {
                val prefix = board.step.toString()+"1"
                """Calculator operator lookup:
One operand: press ×, button ID ${prefix}0
Two operands: press =, button ID ${prefix}1
Current display has ${if (board.expression.contains("×")) "two operands" else "one operand"}. Output its button ID."""
            }
        }
        return AgentPlanner.prompt(lastError+text)
    }

    private fun numeric(b: Board) = b.expression in listOf("","0") || b.expression.endsWith("×")

    // Only the input category is constrained. Keep all ten digit IDs or both operator IDs.
    fun grammar(board: Board): GrammarSpec {
        val base = AgentPlanner.grammar()
        val alternatives = board.targets.filterValues { it.first().isDigit() == numeric(board) }.keys.joinToString(" | ") { "\"\\\"$it\\\"\"" }
        require(alternatives.isNotEmpty())
        val body = base.gbnf.lines().joinToString("\n") { line ->
            when {
                line.startsWith("root ::=") -> line.replace("click | type | swipe | back | wait | submit",
                    if (trace.endsWith("=")) "submit" else "click")
                line.startsWith("target ::=") -> "target ::= "+ alternatives
                line.startsWith("text ::=") -> "text ::= \"\\\"\" [0-9]{1,3} \"\\\"\""
                else -> line
            }
        }
        return base.copy(gbnf=body)
    }

    fun verifyClick(key: String, expression: String, result: String): Boolean {
        if (key.length != 1 || !("$goal=").startsWith(trace+key)) return false
        return if (key == "=") result == product() && trace == goal
        else expression == trace+key
    }

    fun accept(key: String, expression: String, result: String): Outcome {
        if (!verifyClick(key,expression,result)) {
            lastError = "上一步未达到预期，请重新检查当前算式。"
            return Outcome.Retry
        }
        trace += key
        lastError = ""
        return Outcome.Changed
    }

    fun submit(text: String, result: String): Outcome =
        if (trace == "$goal=" && text == result && text == product()) Outcome.Verified else Outcome.Abort

    private fun product() = (goal.first().digitToInt() * goal.last().digitToInt()).toString()
}

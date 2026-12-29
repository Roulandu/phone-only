package com.phoneonly

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import com.phoneonly.core.*
import com.phoneonly.engine.*
import com.phoneonly.engine.llamacpp.LlamaCppEngine
import kotlinx.coroutines.runBlocking

/** Isolated text replay. Does not use the service, issue presses or drive the live benchmark. */
class ChoiceProbe : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val metrics = Bundle()
        val engine = LlamaCppEngine()
        val model = Model.LARGE
        val code = try {
            runBlocking {
                try {
                    val report = inspect(targetContext,model)
                    check(report.allowed)
                    check(engine.load(model.describe(targetContext),report.limit).error == null)
                    for (goal in listOf("1×2","2×3","3×4","4×5","5×6","6×7","7×8","8×9","9×1")) {
                        val calc = Calculator(goal)
                        val expected = (goal.first().digitToInt()*goal.last().digitToInt()).toString()
                        val trace = mutableListOf<String>()
                        for (step in 1..5) {
                            val keys = "0123456789×=".map { it.toString() }
                            val board = Board(calc.trace,if (step>=4) expected else "",keys,step)
                            val action = if (step in listOf(1,3) || goal=="7×8")
                                decide(engine,model,calc,board,CancelToken()) else null
                            trace += when (action) {
                                is Action.Click -> board.targets[action.target] ?: "?"
                                is Action.Submit -> if (action.result == expected) "ok" else "incorrect"
                                else -> if (step in listOf(1,3) || goal=="7×8") "invalid" else "-"
                            }
                            if (step <= 4) {
                                val key = (goal+"=")[step-1].toString()
                                calc.accept(key,calc.trace+key,expected)
                            }
                        }
                        metrics.putString(goal,trace.joinToString(" "))
                    }
                } finally { engine.release() }
            }
            Activity.RESULT_OK
        } catch(e:Exception) {
            metrics.putString("failure",e.message?.take(80))
            Activity.RESULT_CANCELED
        }
        finish(code,metrics)
    }
}

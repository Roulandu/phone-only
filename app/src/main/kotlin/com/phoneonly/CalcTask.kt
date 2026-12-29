package com.phoneonly

import android.app.Activity
import android.content.Intent
import android.os.SystemClock
import com.phoneonly.core.*
import com.phoneonly.engine.*
import com.phoneonly.gui.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

fun openCalculator(activity: Activity) {
    activity.startActivity(Intent(Intent.ACTION_MAIN).setClassName(CALCULATOR,"$CALCULATOR.Calculator")
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

internal fun now() = SystemClock.elapsedRealtime()

internal class CalcTask(
    private val access: CalculatorAccess,
    private val model: Model,
    goal: String,
    private val token: CancelToken,
    private val engine: InferenceEngine,
    private val progress: (Int) -> Unit
) : GuiTask {
    override val metrics = JSONObject()
    private val events = JSONArray()
    private val steps = Steps()
    private val calc = Calculator(goal)
    private val observer = ScreenPerceptor(access)
    private val executor = ActionExecutor(access)
    override var answer = ""
        private set
    private var window = -1
    private var lastPanel: Panel? = null
    private fun guard() {
        check(!token.cancelled && CalculatorAccess.active === access) { "授权中断或任务已停止" }
    }

    private fun panel(): Panel {
        guard()
        val p = observer.read()
        check(p != null && (window < 0 || window == p.window)) { "计算器窗口不可用或已改变" }
        return p
    }

    private suspend fun prepare() {
        val start = now()
        while (observer.read() == null && now()-start < 4500) { guard(); delay(100) }
        val first = panel()
        window = first.window
        if (first.expression !in setOf("","0") || first.result.isNotEmpty()) {
            check(executor.reset(first)) { "请手动清零" }
            delay(450)
        }
        val clean = panel()
        check(clean.expression in setOf("","0") && clean.result.isEmpty()) { "计算器未清零" }
        check(clean.keys.containsAll("0123456789×=".map { it.toString() })) { "计算器按键不完整" }
        lastPanel = clean
    }

    override suspend fun execute(): String {
        metrics.put("steps",events)
        prepare()
        val report = withContext(Dispatchers.IO) { inspect(access,model) }
        metrics.put("limit",report.limit.memoryCeilingMb)
        if (!report.allowed) return "budget"
        metrics.put("configuration","CPU/4/2048/F16/42")
        val loadStart = now()
        val load = engine.load(model.describe(access),report.limit)
        metrics.put("load_ms",now()-loadStart)
        load.error?.let { return it.name }
        while (steps.begin()) {
            guard()
            progress(steps.count)
            val row = JSONObject().put("step",steps.count)
            events.put(row)
            val start = now()
            val p = panel()
            check(p == lastPanel) { "检测到用户操作或页面变化" }
            val board = Board(p.expression,if (calc.trace.endsWith("=")) finalNumber(p) else "",p.keys,steps.count)
            row.put("sense_ms",now()-start)
            val infer = now()
            val action = decide(engine,model,calc,board,token)
            row.put("infer_ms",now()-infer)
            guard()
            check(panel() == p) { "推理期间界面已改变" }
            val checks = ContextCheck(current=true,
                nodes=board.targets.mapValues { Target(true,risk=Risk.Safe) },
                resultReady=calc.trace.endsWith("=") && finalNumber(p).isNotEmpty())
            val permit = action?.let { ActionPolicy.permit(it,checks) }
            val outcome = if (permit != Permit.Execute) {
                row.put("kind","invalid")
                if (permit == Permit.Replan || permit == null) Outcome.Retry else Outcome.Abort
            } else when (action) {
                is Action.Click -> {
                    row.put("kind","click")
                    val key = board.targets[action.target]
                    if (key != null) click(key,p,row) else Outcome.Retry
                }
                is Action.Submit -> {
                    row.put("kind","submit")
                    calc.submit(action.result,finalNumber(p)).also {
                        if (it == Outcome.Verified) answer = action.result
                    }
                }
                else -> {
                    row.put("kind","invalid")
                    Outcome.Retry
                }
            }
            row.put("elapsed_ms",now()-start).put("outcome",outcome.name)
            if (outcome == Outcome.Retry && calc.lastError.isEmpty()) {
                calc.lastError = "动作无效或未生效，请重新选择当前节点。"
            }
            steps.finish(outcome)
        }
        return checkNotNull(steps.terminal)
    }

    private fun finalNumber(p: Panel): String =
        if (p.result.isEmpty() && p.expression.matches(Regex("[0-9]{1,2}"))) p.expression else ""

    private suspend fun click(key: String, before: Panel, row: JSONObject): Outcome {
        val start = now()
        val accepted = executor.press(before,key)
        row.put("execute_ms",now()-start)
        val verify = now()
        if (!accepted) return Outcome.Retry
        var after = before
        var settled = false
        while (now()-verify < 3000) {
            delay(85)
            guard()
            val fresh = panel()
            if (now()-verify > 3000) break
            if (fresh != before && fresh == after && calc.verifyClick(key,fresh.expression,finalNumber(fresh))) {
                settled = true
                break
            }
            after = fresh
        }
        row.put("verify_ms",now()-verify).put("changed",after != before)
        lastPanel = after
        if (!settled) {
            row.put("error", if (after == before) "unchanged" else "unexpected_effect")
            if (after != before) return Outcome.Abort
            calc.lastError = "前一次点击无变化，请重试。"
            return Outcome.Retry
        }
        row.put("effect",when (key) {
            "=" -> "final"
            "×" -> "multiply"
            else -> "digit"
        })
        return calc.accept(key,after.expression,finalNumber(after))
    }
}

internal fun peakKib(): Long = File("/proc/self/status").useLines { lines ->
    lines.first { it.startsWith("VmHWM:") }.filter { it.isDigit() }.toLong()
}

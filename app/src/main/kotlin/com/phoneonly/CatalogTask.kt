package com.phoneonly

import com.phoneonly.core.*
import com.phoneonly.engine.*
import com.phoneonly.gui.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

internal interface GuiTask {
    val metrics: JSONObject
    val answer: String
    suspend fun execute(): String
}

internal class CatalogTask(
    private val access: CalculatorAccess, private val model: Model, private val goal: String,
    private val mode: String, private val session: String, private val token: CancelToken,
    private val engine: InferenceEngine, private val progress: (Int) -> Unit
) : GuiTask {
    private val surface = LocalSurface(access,session)
    private val events = JSONArray()
    override val metrics = JSONObject().put("steps",events)
    override var answer = ""
        private set
    private var window = -1
    private lateinit var last: UiFrame
    private val history = mutableListOf<String>()

    private fun guard() {
        check(!token.cancelled && Catalog.session==session && CalculatorAccess.active===access) { "资料页会话已结束" }
    }

    private fun read(step: Int): UiFrame? {
        guard()
        val frame = surface.read(step) ?: return null
        check(window<0 || window==frame.window) { "资料窗口已切换" }
        return frame
    }

    override suspend fun execute(): String {
        val initial = now()
        while (read(1)==null && now()-initial<4000) delay(100)
        last = checkNotNull(read(1)) { "请检查资料页与无障碍授权" }
        window = last.window
        val report = withContext(Dispatchers.IO) { inspect(access,model) }
        guard()
        metrics.put("limit",report.limit.memoryCeilingMb)
        if (!report.allowed) return "budget"
        metrics.put("configuration","CPU/4/2048/F16/42")
        val start = now()
        val loaded = engine.load(model.describe(access),report.limit)
        metrics.put("load_ms",now()-start)
        loaded.error?.let { return it.name }

        val steps = Steps()
        var retry = false
        while (steps.begin()) {
            guard()
            val n = steps.count
            progress(n)
            val tick = now()
            val row = JSONObject().put("step",n)
            events.put(row)
            val frame = checkNotNull(read(n)) { "资料页不可读" }
            check(frame.sameSurface(last)) { "用户已操作或界面已变化" }
            row.put("sense_ms",now()-tick)
            val plan = now()
            val action = decide(engine,model,frame.prompt(goal,retry),frame.grammar(),token)
            row.put("infer_ms",now()-plan)
            val kind = kindOf(action)
            row.put("kind",kind)
            val outcome = act(frame,action,row)
            if (outcome==Outcome.Changed) history += kind
            retry = outcome==Outcome.Retry
            row.put("elapsed_ms",now()-tick).put("outcome",outcome.name)
            steps.finish(outcome)
        }
        return checkNotNull(steps.terminal)
    }

    private fun kindOf(action: Action?) = when (action) {
        is Action.Click -> "click"
        is Action.Swipe -> "swipe"
        is Action.Type -> "type"
        Action.Back -> "back"
        is Action.Wait -> "wait"
        is Action.Submit -> "submit"
        else -> "invalid"
    }

    private suspend fun act(frame: UiFrame, action: Action?, row: JSONObject): Outcome {
        val fresh = checkNotNull(read(frame.step)) { "推理期间窗口丢失" }
        if (fresh!=frame) {
            row.put("error","stale_surface")
            return Outcome.Abort
        }
        if (action==null || !frame.allows(action)) {
            row.put("error","invalid_action")
            return Outcome.Retry
        }
        if (action !is Action.Submit) return perform(action,frame,row)
        val expected = if (mode=="search") listOf("type","click","back") else listOf("swipe","click","wait")
        if (history!=expected || !frame.effect(action,fresh) || fresh.label(Role.Title)!=goal ||
            Catalog.codes[goal]!=action.result) {
            row.put("error","wrong_result")
            return Outcome.Abort
        }
        answer = action.result
        return Outcome.Verified
    }

    private suspend fun perform(action: Action, frame: UiFrame, row: JSONObject): Outcome {
        guard()
        val start = now()
        val accepted = if (action is Action.Wait) {
            delay(action.ms.toLong())
            true
        } else surface.dispatch(frame,action)
        row.put("execute_ms",now()-start)
        val checkStart = now()
        var previous: UiFrame? = null
        var changed = false
        // ScrollView may expose partially visible rows before its animation settles.
        val settle = if (action is Action.Swipe) 550L else 0L
        while (now()-checkStart < 3000) {
            delay(95)
            val next = checkNotNull(read(frame.step)) { "操作期间窗口丢失" }
            if (now()-checkStart > 3000) break
            if (next!=frame) changed=true
            if (accepted && now()-checkStart>=settle && next==previous && frame.effect(action,next)) {
                row.put("verify_ms",now()-checkStart)
                if ((action is Action.Click && next.label(Role.Title)!=goal) ||
                    (action is Action.Type && action.text!=goal.dropLast(1))) {
                    row.put("error","unexpected_target")
                    return Outcome.Abort
                }
                last=next
                return Outcome.Changed
            }
            previous = next
        }
        val reason = when {
            !changed -> "unchanged"
            action is Action.Type && previous?.label(Role.Field)!=action.text -> "field_mismatch"
            action is Action.Type -> "filter_mismatch"
            else -> "unexpected_effect"
        }
        row.put("verify_ms",now()-checkStart).put("error",reason)
        return if (changed) Outcome.Abort else Outcome.Retry
    }
}

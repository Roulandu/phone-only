package com.phoneonly

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.content.Intent
import kotlinx.coroutines.flow.first
import android.os.SystemClock
import com.phoneonly.core.AgentPlanner
import com.phoneonly.engine.*
import com.phoneonly.engine.llamacpp.LlamaCppEngine
import kotlinx.coroutines.*
import java.io.File

// Only the debug APK registers this instrumentation. Never accept a prompt or file path from adb.
class DeviceProbe : Instrumentation() {
    private var model = Model.SMALL
    private var mode = "baseline"
    private var tx = -1L
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        tx = LocalRun.txBytes()
        if (arguments?.getString("model") == "1.5B") model = Model.LARGE
        mode = arguments?.getString("mode") ?: mode
        start()
    }

    override fun onStart() {
        val result = Bundle()
        val engine = LlamaCppEngine()
        val code = try {
            runBlocking {
                try {
                    if (mode == "ui") verifyUi(result) else measure(engine,result)
                } finally { engine.release() }
                val after = LocalRun.txBytes()
                result.putLong("tx_before",tx)
                result.putLong("tx_after",after)
                result.putInt("attempts",LocalRun.audit.attempts)
                check(LocalRun.audit.noTransmission(tx,after))
            }
            Activity.RESULT_OK
        } catch (e: Throwable) {
            result.putString("failure",e.javaClass.simpleName + " " + e.message?.take(120))
            Activity.RESULT_CANCELED
        }
        finish(code,result)
    }

    private suspend fun verifyUi(result: Bundle) = withTimeout(120000) {
        val activity = startActivitySync(Intent(targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            waitForIdleSync()
            suspend fun submit(item: Model, prompt: String?) {
                withContext(Dispatchers.Main) { LocalRun.run(activity,item,prompt) }
            }
            suspend fun done(item: Model): Ui = LocalRun.state.first { !it.busy && it.model == item }
            submit(Model.SMALL, "用一句话解释飞行模式。")
            LocalRun.state.first { it.output.isNotBlank() || !it.busy }.let { check(it.busy) { it.message } }
            withContext(Dispatchers.Main) { LocalRun.stop() }
            check(done(Model.SMALL).message == "已停止")
            submit(Model.LARGE,null)
            val large = done(Model.LARGE)
            check(large.message.startsWith("GGUF") && large.output.isEmpty())
            submit(Model.SMALL,"用一句话解释飞行模式。")
            val final = done(Model.SMALL)
            check(final.output.isNotBlank() && final.message.startsWith("生成完成")) { final.message }
            result.putString("outcome","ui-stop-switch-retry")
        } finally {
            runOnMainSync { activity.finish() }
        }
    }

    private suspend fun measure(engine: LlamaCppEngine, result: Bundle) {
        result.putString("model",model.size)
        result.putString("mode",mode)
        val report = inspect(targetContext,model,if (mode == "budget") 100 else null)
        result.putString("budget",report.detail.replace('\n',' '))
        if (!report.allowed) {
            result.putString("outcome","rejected")
            check(mode == "budget" || model == Model.LARGE)
            return
        }
        check(mode != "budget")
        result.putInt("limit_mib", report.limit.memoryCeilingMb)
        val descriptor = model.describe(targetContext)
        if (mode == "invalid") {
            check(engine.load(descriptor.copy(path=descriptor.path+".missing"),report.limit).error == EngineError.ModelMissing)
            val corrupt = File.createTempFile("invalid", ".gguf", targetContext.cacheDir)
            try {
                corrupt.writeText("GGUF")
                val broken = descriptor.copy(path=corrupt.path)
                check(engine.load(broken,report.limit).error == EngineError.ModelMissing)
                val hash = com.phoneonly.engine.llamacpp.sha256(corrupt)
                check(engine.load(broken.copy(sha256=hash),report.limit).error == EngineError.ModelIncompatible)
            } finally { corrupt.delete() }
            result.putString("outcome","refused-invalid")
            return
        }
        val before = SystemClock.elapsedRealtime()
        val load = engine.load(descriptor,report.limit)
        check(load.error == null) { "load ${load.error}" }
        result.putLong("load_ms",SystemClock.elapsedRealtime()-before)
        check(engine.load(descriptor,report.limit).error == null)
        runCase(engine, result)
    }

    private suspend fun runCase(engine: LlamaCppEngine, result: Bundle) {
        val isCancel = mode in listOf("prefill","stop")
        val prompt = when (mode) {
            "grammar" -> "请只输出一个 back 动作的 JSON 对象。"
            "prefill","timeout" -> "写一篇文章。" + "科技".repeat(500)
            else -> "请用三句话解释飞行模式的用途，并举一个例子。"
        }
        val grammar = if (mode == "grammar") AgentPlanner.grammar() else null
        val request = GenerationRequest(model.size,AgentPlanner.prompt(prompt),96,2048,grammar,
            seed=42,timeoutMs=if(mode=="timeout") 1 else 120000,cancelToken=CancelToken())
        collectCase(engine,result,request,isCancel)
    }

    private suspend fun collectCase(engine: LlamaCppEngine, result: Bundle,
                                    request: GenerationRequest, isCancel: Boolean) {
        val begin = System.nanoTime()
        var stopped = 0L
        val output = StringBuilder()
        val events = StreamCheck()
        var failure: EngineError? = null
        coroutineScope {
            val watcher = if (mode == "prefill") launch {
                withTimeout(3000) { while (engine.state.value != EngineState.Busy) delay(1) }
                delay(20)
                stopped = System.nanoTime()
                check(engine.cancel())
            } else null
            engine.generate(request).collect { event ->
                events.accept(event)
                when(event) {
                    is GenerationEvent.Token -> {
                        output.append(event.text)
                        if (mode == "stop" && stopped == 0L) {
                            stopped = System.nanoTime()
                            check(engine.cancel())
                        }
                    }
                    is GenerationEvent.Failed -> failure = event.error
                    else -> Unit
                }
            }
            watcher?.cancelAndJoin()
        }
        val end = System.nanoTime()
        events.complete()
        check(engine.state.value == EngineState.Ready)
        result.putLong("total_ms",(end-begin)/1000000)
        val peak = File("/proc/self/status").useLines { lines -> lines.first { it.startsWith("VmHWM:") } }
        result.putString("peak",peak)
        check(peak.filter { it.isDigit() }.toLong() <= 1024L * result.getInt("limit_mib"))
        if (isCancel) {
            verifyStop(engine,result,request,stopped,end,failure)
        } else if (mode == "timeout") {
            check(failure == EngineError.ConstraintTimeout)
        } else {
            check(failure == null && output.isNotBlank()) { "generation $failure" }
            if (request.grammar != null) check(AgentPlanner.checkAction(output.toString()) == null)
            reportStats(engine,result,begin)
        }
        result.putString("outcome",failure?.name ?: "finished")
    }

    private suspend fun verifyStop(engine: LlamaCppEngine, result: Bundle, request: GenerationRequest,
                                   stopped: Long, end: Long, failure: EngineError?) {
        val delayMs = (end-stopped)/1000000
        result.putLong("cancel_ms",delayMs)
        check(stopped > 0 && delayMs <= 200 && failure == EngineError.Cancelled)
        val retry = StreamCheck()
        engine.generate(request.copy(prompt=AgentPlanner.prompt("你好"),maxNewTokens=8)).collect {
            retry.accept(it)
            check(it !is GenerationEvent.Failed)
        }
        retry.complete()
    }

    private fun reportStats(engine: LlamaCppEngine, result: Bundle, begin: Long) {
        val stats = checkNotNull(engine.stats)
        result.putLong("first_ms",(stats.firstNs-begin)/1000000)
        result.putLong("prefill_ms",stats.prefillMs)
        result.putInt("input_tokens",stats.input)
        result.putInt("tokens",stats.generated)
        if (stats.generated > 1) result.putDouble("tokens_s",
            (stats.generated-1)*1.0e9/(stats.lastNs-stats.firstNs))
        result.putString("config","CPU ctx=2048 KV=F16 threads=4")
    }
}

package com.phoneonly

import android.app.*
import android.content.Intent
import android.os.IBinder
import com.phoneonly.engine.CancelToken
import com.phoneonly.gui.CalculatorAccess
import com.phoneonly.memory.Vault
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

internal object CalculatorStatus {
    val busy = MutableStateFlow(false)
    val message = MutableStateFlow("清零当前算式后启动，保留历史。")
    var stop: (() -> Unit)? = null
}

class AgentForegroundService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val manager get() = getSystemService(NotificationManager::class.java)
    override fun onBind(intent: Intent): IBinder? = null

    private fun notification(title: String, running: Boolean): Notification {
        val open = PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this,1,Intent(this,javaClass).setAction("stop"),PendingIntent.FLAG_IMMUTABLE)
        val b = Notification.Builder(this,"local").setSmallIcon(R.drawable.ic_inference)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setContentTitle(title).setContentIntent(open).setOnlyAlertOnce(true).setOngoing(running)
            .setUsesChronometer(running).setWhen(started)
        if (running) b.addAction(Notification.Action.Builder(null,"停止",stop).build())
        return b.build()
    }
    private var started = System.currentTimeMillis()
    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        manager.createNotificationChannel(NotificationChannel("local","本地推理",NotificationManager.IMPORTANCE_LOW))
        if (intent?.action == "stop") {
            CalculatorStatus.stop?.invoke() ?: LocalRun.stop()
            if (!CalculatorStatus.busy.value) stopSelf()
            return START_NOT_STICKY
        }
        if (CalculatorStatus.busy.value) return START_NOT_STICKY
        started = System.currentTimeMillis()
        startForeground(42,notification("正在设备上生成",true))
        if (intent?.action == "calculator" || intent?.action == "catalog") {
            val model = Model.entries.firstOrNull { it.size == intent.getStringExtra("model") }
            val goal = intent.getStringExtra("goal").orEmpty()
            val catalog = intent.action=="catalog"
            val mode = intent.getStringExtra("mode").orEmpty()
            val session = intent.getStringExtra("session").orEmpty()
            val valid = if (catalog) Catalog.valid(goal,mode) && session==Catalog.session
                else goal.matches(Regex("[1-9]×[1-9]")) && Catalog.session==null
            if (model != null && valid && !LocalRun.state.value.busy)
                launchTask(goal,model,intent.getStringExtra("run"),mode,if (catalog) session else null)
            else if (!LocalRun.state.value.busy) stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun launchTask(goal: String, model: Model, run: String?, mode: String, session: String?) {
        val title = if (session==null) "计算器" else "资料卡"
        val engine = createEngine()
        val token = CancelToken()
        val cancel: () -> Unit = { token.cancelled = true }
        CalculatorStatus.stop = cancel
        CalculatorStatus.busy.value = true
        CalculatorAccess.onLoss = cancel
        CalculatorStatus.message.value = "正在准备$title"
        val sent = LocalRun.txBytes()
        scope.launch {
            var metrics = JSONObject()
            var status = "stopped"
            var answer = ""
            try {
                val access = checkNotNull(CalculatorAccess.active) { "无障碍服务未连接" }
                val progress: (Int) -> Unit = {
                    CalculatorStatus.message.value = "第 $it 步，共 5 步"
                    manager.notify(42,notification("$title · 第 $it 步",true))
                }
                val task = if (session==null) CalcTask(access,model,goal,token,engine,progress)
                    else CatalogTask(access,model,goal,mode,session,token,engine,progress)
                metrics = task.metrics
                withContext(Dispatchers.IO) { Vault(this@AgentForegroundService).save("任务中断，未确认完成") }
                status = withTimeout(240000) { task.execute() }
                answer = task.answer
            } catch (e: Exception) {
                status = when {
                    token.cancelled -> "cancelled"
                    e is TimeoutCancellationException -> "timeout"
                    else -> "error"
                }
                metrics.put("reason",if (e is IllegalStateException) e.message?.take(60) else e.javaClass.simpleName)
            } finally {
                withContext(NonCancellable) {
                    engine.release()
                    finishTask(model,run,metrics,status,sent,answer,title)
                }
            }
        }
    }

    private suspend fun finishTask(model: Model, run: String?, metrics: JSONObject,
                                   outcome: String, sent: Long, answer: String, title: String) {
        var status = outcome
        val peak = peakKib()
        val after = LocalRun.txBytes()
        if (peak > metrics.optLong("limit",Long.MAX_VALUE/1024)*1024L) status = "memory"
        if (!LocalRun.audit.noTransmission(sent,after)) status = "audit"
        val count = metrics.optJSONArray("steps")?.length() ?: 0
        val message = when (status) {
            "success" -> "$title · 结果 $answer · 已核验 $count 步"
            "budget","memory" -> "内存预算不足，请关闭其他应用"
            "limit" -> "已用完 5 步，未能提交正确结果"
            "blocked" -> "界面与目标不符，已停止"
            "cancelled" -> "任务已取消或授权中断"
            "error" -> metrics.optString("reason","请检查授权和任务窗口")
            else -> "第 $count 步中止 · $status"
        }
        metrics.put("status",status).put("id",run).put("peak_kib",peak)
            .put("tx_before",sent).put("tx_after",after).put("attempts",LocalRun.audit.attempts)
        withContext(Dispatchers.IO) {
            metrics.put("vault",runCatching {
                val vault = Vault(this@AgentForegroundService)
                val summary = "${model.size} · $count · $status"
                vault.save(summary)
                vault.latest() == summary
            }.getOrDefault(false))
            if (run != null && run.matches(Regex("[0-9]{1,20}"))) {
                val temp = File(cacheDir,"trial.tmp")
                temp.writeText(metrics.toString())
                temp.renameTo(File(cacheDir,"trial.json"))
            }
        }
        CalculatorStatus.message.value = message
        CalculatorStatus.busy.value = false
        CalculatorStatus.stop = null
        CalculatorAccess.onLoss = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        manager.notify(43,notification(message,false))
        stopSelf()
    }

    override fun onDestroy() {
        CalculatorStatus.stop?.invoke()
        scope.cancel()
        super.onDestroy()
    }
}

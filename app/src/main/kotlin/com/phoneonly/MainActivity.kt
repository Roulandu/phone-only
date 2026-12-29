package com.phoneonly

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.phoneonly.core.AgentPlanner
import com.phoneonly.engine.*
import com.phoneonly.engine.llamacpp.LlamaCppEngine
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

internal data class Ui(val model: Model = Model.LARGE, val busy: Boolean = false,
    val message: String = "选择已侧载的模型，检查文件和内存预算。", val output: String = "")

internal fun createEngine(): InferenceEngine = LlamaCppEngine()

internal object LocalRun {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val engine = LlamaCppEngine()
    private var token = CancelToken()
    private val ui = MutableStateFlow(Ui())
    val state: kotlinx.coroutines.flow.StateFlow<Ui> get() = ui
    val audit = com.phoneonly.egress.EgressAudit()
    fun txBytes() = android.net.TrafficStats.getUidTxBytes(android.os.Process.myUid())
    fun stop() {
        token.cancelled = true
        scope.launch { engine.cancel() }
    }
    fun run(context: Context, model: Model, prompt: String?) {
        if (ui.value.busy || CalculatorStatus.busy.value) return
        val sent = txBytes()
        val app = context.applicationContext
        val service = Intent(app,AgentForegroundService::class.java)
        token = CancelToken()
        ui.value = Ui(model,true,"正在核对文件…")
        scope.launch {
            try {
                if (prompt != null) app.startForegroundService(service)
                engine.release()
                val check = withContext(Dispatchers.IO) { inspect(app,model) }
                ui.value = ui.value.copy(message = check.detail)
                if (!check.allowed || prompt == null || token.cancelled) return@launch
                ui.value = ui.value.copy(message = "正在加载 · ${model.size}")
                val loaded = engine.load(model.describe(app),check.limit)
                if (loaded.error != null) error("加载失败 · ${loaded.error}")
                if (token.cancelled) return@launch
                ui.value = ui.value.copy(message = "正在设备上生成…")
                val request = GenerationRequest(model.size,AgentPlanner.prompt(prompt),128,2048,null,
                    seed=42,timeoutMs=120000,cancelToken=token)
                engine.generate(request).collect { event ->
                    ui.value = when (event) {
                        is GenerationEvent.Token -> ui.value.copy(output = ui.value.output + event.text)
                        is GenerationEvent.Failed -> ui.value.copy(message = "已结束 · ${event.error}")
                        GenerationEvent.Finished -> ui.value.copy(message = "生成完成 · ${engine.stats?.generated} tokens")
                        is GenerationEvent.Timings -> ui.value
                    }
                }
            } catch (failure: Exception) {
                ui.value = ui.value.copy(message = failure.message ?: "本地推理失败")
            } finally {
                engine.release()
                if (prompt != null) app.stopService(service)
                ui.value = ui.value.copy(busy = false, message = when {
                    !audit.noTransmission(sent,txBytes()) -> "发送计数异常或不可用，请检查系统网络统计。"
                    token.cancelled -> "已停止"
                    else -> ui.value.message
                })
            }
        }
    }

    @Composable fun Screen(context: Context) {
        val data by ui.collectAsState()
        val running by CalculatorStatus.busy.collectAsState()
        var input by remember { mutableStateOf("用一句话解释飞行模式。") }
        MaterialTheme(colorScheme = lightColorScheme(primary=Color(0xFF006B57), background=Color(0xFFF3F6F4))) {
            Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
                Column(Modifier.safeDrawingPadding().imePadding().verticalScroll(rememberScrollState())
                    .padding(24.dp).widthIn(max = 720.dp),verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text("PHONE ONLY   /   M2",color=MaterialTheme.colorScheme.primary,
                        style=MaterialTheme.typography.labelLarge,fontWeight=FontWeight.Bold)
                    Text("离线助手",style=MaterialTheme.typography.headlineLarge,fontWeight=FontWeight.Bold)
                    Text("CPU   ·   2048 tokens   ·   KV 未量化",color=Color(0xFF50615B))
                    Surface(shape=RoundedCornerShape(20.dp),color=Color.White,modifier=Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                            Text("Qwen2.5 Instruct   /   Q4_K_M",fontWeight=FontWeight.Bold)
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Model.entries.forEach { item ->
                                    FilterChip(data.model == item, { run(context,item,null) },
                                        label={ Text(item.size) },enabled=!data.busy && !running)
                                }
                                TextButton({ run(context,data.model,null) },enabled=!data.busy && !running) { Text("检查模型") }
                            }
                            Text("目标 SHA-256  ·  ${data.model.digest}",style=MaterialTheme.typography.bodySmall)
                            Text(data.message,color=MaterialTheme.colorScheme.primary)
                        }
                    }
                    CalculatorCard(context as android.app.Activity,data.model,data.busy,running)
                    CatalogCard(context,data.model,!running && !data.busy)
                    Text("文本推理",style=MaterialTheme.typography.titleMedium)
                    OutlinedTextField(input,{ input=it },enabled=!data.busy && !running,label={Text("输入问题")},
                        modifier=Modifier.fillMaxWidth(),minLines=2,shape=RoundedCornerShape(16.dp))
                    Button({ if(data.busy) stop() else run(context,data.model,input.trim()) },
                        enabled=!running && (data.busy || input.isNotBlank()),modifier=Modifier.fillMaxWidth().height(52.dp)) {
                        Text(if(data.busy) "停止" else "开始离线生成")
                    }
                    Text("模型输出",fontWeight=FontWeight.Bold)
                    Text(data.output.ifEmpty { "生成的内容会逐段显示在这里。" })
                    VaultCard(context, running || data.busy)
                    Text("网页浏览、云端语音和在线更新需要联网，离线版已禁用。",style=MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        setContent { LocalRun.Screen(this) }
    }
}

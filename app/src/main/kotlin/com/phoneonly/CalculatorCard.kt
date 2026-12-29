package com.phoneonly

import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.phoneonly.gui.CALCULATOR
import com.phoneonly.gui.CalculatorAccess
import com.phoneonly.memory.Vault
import kotlinx.coroutines.*

@Composable
internal fun CalculatorCard(activity: Activity, model: Model, busy: Boolean, running: Boolean) {
    val status by CalculatorStatus.message.collectAsState()
    var expr by remember { mutableStateOf("7×8") }
    var warning by remember { mutableStateOf("") }
    val enabled = !busy && !running
    Surface(shape=RoundedCornerShape(20.dp),modifier=Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            Text("系统计算器 · 最多五步",style=MaterialTheme.typography.titleMedium)
            Text("无障碍 → 已下载的服务 → Phone Only · 计算器 → 开启。仅在任务中操作荣耀计算器或本应用资料页。未开启不能执行，在同一处关闭即中止。",style=MaterialTheme.typography.bodySmall)
            Row {
                TextButton({ activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                    enabled=enabled) { Text("管理无障碍授权") }
                TextButton({ activity.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE,activity.packageName)) },enabled=enabled) { Text("通知设置") }
            }
            OutlinedTextField(expr,{expr=it.replace('x','×').replace('*','×')},enabled=enabled,
                label={ Text("乘法任务 · 两个 1 至 9 的数字") },singleLine=true,modifier=Modifier.fillMaxWidth())
            Button({
                if (running) CalculatorStatus.stop?.invoke()
                else warning = startCalculation(activity,model,expr)
            },enabled=running || (enabled && expr.matches(Regex("[1-9]×[1-9]"))),
                modifier=Modifier.fillMaxWidth().height(50.dp)) {
                Text(if(running) "停止任务" else "清零并启动计算器 · ${model.size}")
            }
            Text(warning.ifEmpty { status },style=MaterialTheme.typography.bodyMedium)
        }
    }
}

private fun startCalculation(activity: Activity, model: Model, expr: String): String {
    if (CalculatorAccess.active == null) return "请先手动开启无障碍服务。如已开启，请重新连接。"
    if (activity.packageManager.getLaunchIntentForPackage(CALCULATOR) == null) return "未检测到荣耀计算器"
    if (!activity.getSystemService(NotificationManager::class.java).areNotificationsEnabled())
        CalculatorStatus.message.value = "通知已关闭，可返回本页停止任务"
    return try {
        activity.startForegroundService(Intent(activity,AgentForegroundService::class.java)
            .setAction("calculator").putExtra("goal",expr).putExtra("model",model.size))
        openCalculator(activity)
        ""
    } catch (_: RuntimeException) {
        CalculatorStatus.stop?.invoke()
        "无法打开系统计算器"
    }
}

@Composable
internal fun VaultCard(activity: Activity, busy: Boolean) {
    val vault = remember { Vault(activity.applicationContext) }
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { response ->
        val uri = response.data?.data
        if (response.resultCode == Activity.RESULT_OK && uri != null) {
            if (uri.authority != "com.android.externalstorage.documents") notice = "仅允许导出到设备本地存储"
            else scope.launch {
                notice = withContext(Dispatchers.IO) {
                    runCatching {
                        vault.export(true) { checkNotNull(activity.contentResolver.openOutputStream(uri,"wt")) }
                        "已导出加密摘要"
                    }.getOrDefault("导出失败，请检查本地目录")
                }
            }
        }
    }
    Text("仅保留最近一次任务的加密摘要，无云端存储。",style=MaterialTheme.typography.bodySmall)
    Row {
        TextButton({ scope.launch {
            notice = withContext(Dispatchers.IO) { runCatching { vault.latest() ?: "暂无摘要" }.getOrDefault("摘要不可读") }
        } },enabled=!busy) { Text("查看摘要") }
        TextButton({ confirm=true },enabled=!busy) { Text("导出密文") }
        TextButton({ vault.erase(); notice="已清除" },enabled=!busy) { Text("清除摘要") }
    }
    if (notice.isNotBlank()) Text(notice)
    if (confirm) AlertDialog(onDismissRequest={confirm=false},title={ Text("导出最近一次任务摘要？") },
        text={ Text("仅包含模型、步数和状态。请选择本地目录。密钥保留在本机，卸载后导出文件将无法解密。") },
        confirmButton={ TextButton({
            confirm=false
            picker.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/octet-stream").putExtra(Intent.EXTRA_LOCAL_ONLY,true)
                .putExtra(Intent.EXTRA_TITLE,"phone-only-task.enc"))
        }) { Text("选择本地目录") } },
        dismissButton={ TextButton({confirm=false}) { Text("取消") } })
}

package com.phoneonly

import android.app.ActivityManager
import android.content.Context
import com.phoneonly.core.AgentPlanner
import com.phoneonly.engine.*
import com.phoneonly.engine.llamacpp.sha256
import java.io.File
import java.io.RandomAccessFile

enum class Model(val size: String, val digest: String, val layers: Int, val headSize: Int) {
    SMALL("0.5B","74a4da8c9fdbcd15bd1f6d01d621410d31c6fc00986f5eb687824e7b93d7a9db",24,64),
    LARGE("1.5B","6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e",28,128);
    val filename get() = "qwen2.5-${size.lowercase()}-instruct-q4_k_m.gguf"
    fun file(context: Context) = File(context.filesDir,filename)
    fun describe(context: Context) = ModelDescriptor(size,file(context).path,digest)
}

data class Check(val allowed: Boolean, val detail: String, val limit: ResourceLimits)

fun inspect(context: Context, model: Model, cap: Int? = null): Check {
    val file = model.file(context)
    require(file.isFile) { "未找到 ${model.filename}，请先侧载至应用私有目录。" }
    require(sha256(file) == model.digest) { "SHA-256 不匹配，请重新侧载官方权重。" }
    val (version,tensors,keys) = RandomAccessFile(file,"r").use {
        require(it.readInt() == 0x47475546) { "GGUF 文件头无效" }
        Triple(Integer.reverseBytes(it.readInt()),java.lang.Long.reverseBytes(it.readLong()),
            java.lang.Long.reverseBytes(it.readLong()))
    }
    require(version == 3 && tensors > 0 && keys > 0) { "不兼容的 GGUF 版本" }
    val info = ActivityManager.MemoryInfo()
    context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
    val ram = ((info.totalMem + (1L shl 30) - 1) shr 30).toInt()
    val available = (info.availMem shr 20).toInt()
    val reserve = maxOf(384,(info.threshold shr 20).toInt())
    val ceiling = minOf(cap ?: Int.MAX_VALUE, available - reserve)
    val weight = ((file.length()+1048575) shr 20).toInt()
    // Both verified Qwen2.5 models have two KV heads. K and V are FP16.
    val kv = 2048 * model.layers * 2 * model.headSize * 2 * 2 / 1048576
    val need = weight + kv + 448
    val limits = ResourceLimits(2048,KvQuant.Off,Backend.Cpu,ceiling)
    val ok = AgentPlanner.allows(ram,2048,KvQuant.Off,ceiling,need)
    val report = "GGUF v$version · $tensors tensors · $keys keys\n" +
        "可用 $available · 预留 $reserve · 上限 $ceiling MiB\n" +
        "权重 $weight + KV $kv + 运行时 448 = $need MiB"
    return Check(ok,if (ok) report else "$report\n拒绝加载，内存差额 ${(need-ceiling).coerceAtLeast(0)} MiB，请释放内存或换小模型。",limits)
}

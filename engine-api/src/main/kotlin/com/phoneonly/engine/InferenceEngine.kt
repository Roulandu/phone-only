package com.phoneonly.engine

/** 引擎生命周期状态，用于 UI 与诊断展示。 */
enum class EngineState { Unloaded, Loading, Ready, Busy, Failed, Released }

/**
 * 一次生成请求。全部字段必填（除标注默认值者），避免实现各自脑补默认行为。
 * 该结构是跨模块契约，修改等同修改公共接口。
 */
data class GenerationRequest(
    val modelId: String,               // 已安装模型的本地标识，非下载 URL
    val prompt: String,                // 调用方已完成模板渲染，引擎不做模板拼接
    val maxNewTokens: Int,             // 硬上限；agent 动作场景建议 256
    val contextBudgetTokens: Int,      // 本次请求允许的总上下文（输入 + 生成），见 ADR-0004
    val grammar: GrammarSpec?,         // null = 不约束；动作输出必须非 null
    val temperature: Float = 0f,       // 动作规划固定 0f，保证可复现
    val seed: Long = 0L,               // 0 表示由实现决定；测试用例必须显式给定
    val timeoutMs: Long,               // 超时后实现必须产生 Failed(ConstraintTimeout)并停止占用算力
    val cancelToken: CancelToken,      // 取消信号，见 §5
)

/** GBNF 语法约束。语法文本由 core 侧持有，引擎只负责应用。 */
data class GrammarSpec(
    val grammarId: String,             // 例如 "action.v1"，用于日志与回归对照
    val gbnf: String,                  // 语法正文，见 ADR-0003
)

/** 生成过程事件流。实现必须保证事件顺序合法（见下表）。 */
sealed interface GenerationEvent {
    data class Timings(val prefillMs: Long, val tokensGenerated: Int) : GenerationEvent
    data class Token(val text: String) : GenerationEvent
    data object Finished : GenerationEvent
    data class Failed(val error: EngineError) : GenerationEvent
}

/** 失败分类。业务层依据类别决定重规划还是中止。 */
enum class EngineError {
    OutOfMemory,          // 权重或 KV 分配失败 → 降档位或中止，不重试
    ModelMissing,         // 模型文件缺失/校验失败 → 引导侧载（REG-008）
    ModelIncompatible,    // GGUF 架构或词表不支持 → 提示更换模型
    GrammarRejected,      // 语法无法编译或与模型冲突 → 上报，属工程缺陷
    ConstraintTimeout,    // 超时（温控降频常见）→ 允许一次重试
    Cancelled,            // 调用方取消
    OutputUnparseable,    // 已尽力约束仍不可解析 → 触发重规划（REG-002）
    EngineUnavailable,    // 原生库加载失败等 → 中止任务并诊断
}

interface InferenceEngine {
    val state: kotlinx.coroutines.flow.StateFlow<EngineState>

    /** 加载模型。必须幂等；同一 modelId 重复调用不得重复占用内存。 */
    suspend fun load(model: ModelDescriptor, limits: ResourceLimits): LoadOutcome

    /** 主入口：受限解码生成，事件流式返回。 */
    fun generate(request: GenerationRequest): kotlinx.coroutines.flow.Flow<GenerationEvent>

    /** 多模态编码（M1 允许抛 Unsupported，由 supports 声明）。 */
    suspend fun encodeImage(bytes: ByteArray, maxWidth: Int): ImageEmbeddingOutcome

    /** 立即停止当前生成并归还算力；返回是否确有进行中的生成被取消。 */
    suspend fun cancel(): Boolean

    /** 卸载模型，释放权重与 KV。调用后实例可再次 load。 */
    suspend fun release()

    /** 能力声明，供 core 组装提示前决策。 */
    fun capabilities(): EngineCapabilities
}

/** 加载前必须显式声明的资源上限，防止引擎自行扩到爆内存。 */
data class ResourceLimits(
    val maxContextTokens: Int,         // 设备档位决定，见支持范围文档
    val kvQuant: KvQuant,              // Q8 / Q4 / Off
    val preferBackend: Backend,        // Auto / Cpu / Gpu / Npu
    val memoryCeilingMb: Int,          // 权重 + KV 的总上限，超出返回 OutOfMemory
)

enum class KvQuant { Off, Q8, Q4 }
enum class Backend { Auto, Cpu, Gpu, Npu }

data class EngineCapabilities(
    val supportsGrammar: Boolean,
    val supportsImageInput: Boolean,
    val supportsKvQuant: Set<KvQuant>,
    val supportsBackend: Set<Backend>,
    val maxContextTokens: Int,
)

data class ModelDescriptor(val id: String, val path: String, val sha256: String)
data class LoadOutcome(val error: EngineError? = null)
enum class ImageEmbeddingOutcome { Unsupported }
class CancelToken {
    @Volatile var cancelled = false
}

class StreamCheck {
    private var hasText = false
    private var ended = false
    fun accept(event: GenerationEvent) {
        check(!ended)
        when (event) {
            is GenerationEvent.Token -> hasText = hasText || event.text.isNotBlank()
            is GenerationEvent.Timings -> check(!hasText)
            GenerationEvent.Finished -> { check(hasText); ended = true }
            is GenerationEvent.Failed -> ended = true
        }
    }
    fun complete() = check(ended)
}

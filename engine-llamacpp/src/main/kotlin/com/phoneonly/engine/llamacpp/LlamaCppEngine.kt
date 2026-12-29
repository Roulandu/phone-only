package com.phoneonly.engine.llamacpp

import com.phoneonly.engine.*
import java.io.File
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.security.MessageDigest
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private object Native {
    init { System.loadLibrary("phone") }
    external fun open(path: ByteArray, size: Int): Long
    external fun close(handle: Long)
    external fun arm(handle: Long, timeout: Long)
    external fun stop(handle: Long)
    external fun status(handle: Long): Int
    external fun start(handle: Long, input: ByteArray, grammar: ByteArray?,
                       budget: Int, limit: Int, temperature: Float, seed: Int): Int
    external fun next(handle: Long): ByteArray?
}

data class Stats(val input: Int, val generated: Int, val prefillMs: Long, val firstNs: Long, val lastNs: Long)

fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().buffered().use {
        val block = ByteArray(256 * 1024)
        while (true) {
            val n = it.read(block)
            if (n < 0) break
            digest.update(block, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

// Only stop() may race native decoding. The monitor protects handle lifetime during cancellation.
class LlamaCppEngine : InferenceEngine {
    private val gate = Mutex()
    private var handle = 0L
    private var current: ModelDescriptor? = null
    private var config: ResourceLimits? = null
    private val lifecycle = MutableStateFlow(EngineState.Unloaded)
    override val state = lifecycle.asStateFlow()
    @Volatile var stats: Stats? = null
        private set

    override fun capabilities() = EngineCapabilities(true, false, setOf(KvQuant.Off), setOf(Backend.Cpu), 4096)
    override suspend fun encodeImage(bytes: ByteArray, maxWidth: Int) = ImageEmbeddingOutcome.Unsupported

    private fun fits(file: File, id: String, limits: ResourceLimits): Boolean {
        val bytesPerToken = when (id) {
            "0.5B" -> 24 * 64 * 8
            "1.5B" -> 28 * 128 * 8
            else -> return false
        }
        val bytes = file.length() + bytesPerToken * limits.maxContextTokens + 448L * 1048576
        return bytes <= limits.memoryCeilingMb * 1048576L
    }

    override suspend fun load(model: ModelDescriptor, limits: ResourceLimits) = withContext(Dispatchers.IO) {
        gate.withLock {
            if (model == current && config == limits && handle != 0L) return@withLock LoadOutcome()
            unload()
            lifecycle.value = EngineState.Loading
            val error = try {
                val file = File(model.path)
                when {
                    !file.isFile || sha256(file) != model.sha256 -> EngineError.ModelMissing
                    limits.kvQuant != KvQuant.Off || limits.preferBackend != Backend.Cpu ||
                        limits.maxContextTokens !in 1..4096 -> EngineError.ModelIncompatible
                    !fits(file,model.id,limits) -> EngineError.OutOfMemory
                    else -> {
                        val ptr = Native.open(model.path.toByteArray(), limits.maxContextTokens)
                        when (ptr) {
                            0L -> EngineError.ModelIncompatible
                            -1L -> EngineError.EngineUnavailable
                            else -> { handle = ptr; current = model; config = limits; null }
                        }
                    }
                }
            } catch (_: LinkageError) { EngineError.EngineUnavailable }
              catch (_: java.io.IOException) { EngineError.ModelMissing }
            lifecycle.value = if (error == null) EngineState.Ready else EngineState.Failed
            LoadOutcome(error)
        }
    }

    override suspend fun cancel() = synchronized(this) {
        if (state.value != EngineState.Busy) false else { Native.stop(handle); true }
    }

    private fun unload() {
        if (handle != 0L) Native.close(handle)
        handle = 0L
        current = null
        config = null
        stats = null
        lifecycle.value = EngineState.Released
    }
    override suspend fun release() {
        cancel()
        withContext(Dispatchers.IO) { gate.withLock { unload() } }
    }

    override fun generate(request: GenerationRequest): Flow<GenerationEvent> = flow {
        gate.withLock {
            val budget = request.contextBudgetTokens
            if (current?.id != request.modelId || handle == 0L) {
                emit(GenerationEvent.Failed(EngineError.ModelMissing))
                return@withLock
            }
            if (budget !in 1..config!!.maxContextTokens || request.maxNewTokens !in 1 until budget ||
                request.timeoutMs !in 1..3600000 || request.prompt.length > budget * 16) {
                emit(GenerationEvent.Failed(EngineError.OutOfMemory))
                return@withLock
            }
            if (request.cancelToken.cancelled) {
                emit(GenerationEvent.Failed(EngineError.Cancelled))
                return@withLock
            }
            stats = null
            synchronized(this@LlamaCppEngine) {
                Native.arm(handle, request.timeoutMs)
                lifecycle.value = EngineState.Busy
            }
            val error = try {
                coroutineScope {
                    val watcher = launch(Dispatchers.IO) {
                        while (isActive && !request.cancelToken.cancelled) delay(5)
                        if (isActive) cancelRunning()
                    }
                    try { decode(request) { emit(GenerationEvent.Token(it)) } }
                    finally { watcher.cancelAndJoin() }
                }
            } finally {
                synchronized(this@LlamaCppEngine) { lifecycle.value = EngineState.Ready }
            }
            emit(if (error == null) GenerationEvent.Finished else GenerationEvent.Failed(error))
        }
    }.flowOn(Dispatchers.Default).buffer(0)

    private suspend fun cancelRunning() { cancel() }

    private fun interruption() = when (Native.status(handle)) {
        1 -> EngineError.Cancelled
        2 -> EngineError.ConstraintTimeout
        else -> null
    }

    private suspend fun decode(r: GenerationRequest, send: suspend (String) -> Unit): EngineError? {
        val start = System.nanoTime()
        val n = Native.start(handle, r.prompt.toByteArray(), r.grammar?.gbnf?.toByteArray(),
            r.contextBudgetTokens, r.maxNewTokens, r.temperature, r.seed.toInt())
        val elapsed = (System.nanoTime() - start) / 1000000
        interruption()?.let { return it }
        if (n == -2) return EngineError.OutOfMemory
        if (n == -3) return EngineError.GrammarRejected
        if (n <= 0) return EngineError.EngineUnavailable
        val decoder = Charsets.UTF_8.newDecoder()
        val bytes = ByteBuffer.allocate(4100)
        val chars = CharBuffer.allocate(4100)
        var first = 0L
        var emitted = false
        for (i in 1..r.maxNewTokens) {
            currentCoroutineContext().ensureActive()
            val part = Native.next(handle)
            val now = System.nanoTime()
            interruption()?.let { return it }
            if (part == null) return EngineError.EngineUnavailable
            if (part.isEmpty()) break
            if (i == 1) first = now
            stats = Stats(n,i,elapsed,first,now)
            bytes.put(part).flip()
            if (decoder.decode(bytes, chars, false).isError) return EngineError.OutputUnparseable
            bytes.compact()
            chars.flip()
            if (chars.hasRemaining()) {
                val text = chars.toString()
                if (text.isNotBlank()) emitted = true
                send(text)
            }
            chars.clear()
        }
        return if (emitted) null else EngineError.OutputUnparseable
    }
}

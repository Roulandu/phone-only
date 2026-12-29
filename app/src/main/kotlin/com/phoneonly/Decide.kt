package com.phoneonly

import com.phoneonly.core.*
import com.phoneonly.engine.*

internal suspend fun decide(
    engine: InferenceEngine, model: Model, calc: Calculator, board: Board, token: CancelToken
): Action? = decide(engine,model,calc.prompt(board),calc.grammar(board),token)

internal suspend fun decide(
    engine: InferenceEngine, model: Model, prompt: String, grammar: GrammarSpec, token: CancelToken
): Action? {
    val request = GenerationRequest(model.size,prompt,40,2048,grammar,
        seed=42,timeoutMs=30000,cancelToken=token)
    val text = StringBuilder()
    val check = StreamCheck()
    var failure: EngineError? = null
    engine.generate(request).collect { event ->
        check.accept(event)
        when (event) {
            is GenerationEvent.Token -> text.append(event.text)
            is GenerationEvent.Failed -> failure = event.error
            else -> Unit
        }
    }
    check.complete()
    if (failure == EngineError.OutputUnparseable) return null
    if (failure != null) error("推理中止 · $failure")
    return parseAction(text.toString())
}

package com.phoneonly.core

import com.phoneonly.engine.*

object AgentPlanner {
    fun prompt(input: String): String {
        require(input.isNotBlank() && "<|" !in input) { "输入不能为空或包含模型控制标记" }
        return "<|im_start|>user\n$input<|im_end|>\n<|im_start|>assistant\n"
    }

    fun allows(ram: Int, ctx: Int, kv: KvQuant, mb: Int, required: Int): Boolean {
        val max = when {
            ram >= 16 -> 32768
            ram >= 12 -> 16384
            ram >= 8 -> 4096
            else -> 0
        }
        return ctx in 1..max && kv == KvQuant.Off && required in 1..mb
    }

    // Canonical single-action JSON. Never salvage a substring from arbitrary model text.
    private val forms = listOf(
        """"back"""",
        """"click","target":"[0-9]{1,9}"""",
        """"type","target":"[0-9]{1,9}","text":"[^"\\\x00-\x1F]{1,512}"""",
        """"swipe","direction":"(up|down|left|right)","distance":"(short|medium|long)"""",
        """"wait","ms":([1-9][0-9]{0,2}|[1-4][0-9]{3}|5000)""",
        """"submit","result":"[^"\\\x00-\x1F]{1,512}""""
    ).map { Regex("""\{"action":$it\}""") }

    fun checkAction(input: String): EngineError? =
        if (input.length <= 1100 && forms.any { it.matches(input) }) null else EngineError.OutputUnparseable

    fun grammar() = GrammarSpec("action.v1",checkNotNull(
        javaClass.getResourceAsStream("/grammar/action.v1.gbnf")).bufferedReader().use { it.readText() })
}

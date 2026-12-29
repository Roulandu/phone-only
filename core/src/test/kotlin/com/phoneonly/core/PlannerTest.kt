package com.phoneonly.core

import com.phoneonly.engine.*
import org.junit.Assert.*
import org.junit.Test

class PlannerTest {
    @Test fun budgets() {
        for ((ram, max) in listOf(8 to 4096, 12 to 16384, 16 to 32768)) {
            for (kv in KvQuant.entries) {
                fun fits(ctx: Int, mb: Int) = AgentPlanner.allows(ram, ctx, kv, mb, 600)
                assertEquals(kv == KvQuant.Off, fits(max, 600))
                assertFalse(fits(max + 1, 601))
                assertFalse(fits(max, 599))
            }
        }
        assertFalse(AgentPlanner.allows(6,2048,KvQuant.Off,1600,600))
    }
    @Test fun actions() {
        val fixtures = listOf(
            """{"action":"back"}""", """{"action":"type","target":"3","text":"你好"}""",
            """{"action":"swipe","direction":"up","distance":"long"}""",
            """{"action":"click","target":"7"}""", """{"action":"wait","ms":5000}""",
            """{"action":"submit","result":"OK"}"""
        )
        for (input in fixtures) {
            assertNull(AgentPlanner.checkAction(input))
            assertEquals(EngineError.OutputUnparseable, AgentPlanner.checkAction(input.dropLast(1)))
        }
        for (input in listOf("请点击", "[]", "{}", """{"action":"wait","ms":5001}""",
            """{"action":"click","x":1}""", """{"action":"other"}""",
            """{"action":"submit","result":""}""", """{"action":"back","action":"back"}""",
            """{"action":"type","target":"2","text":"X"}""".replace("X","x".repeat(513)))) {
            assertEquals(EngineError.OutputUnparseable, AgentPlanner.checkAction(input))
        }
    }
    @Test fun promptIsWrappedOnce() {
        val prompt = AgentPlanner.prompt("测试")
        assertEquals("<|im_start|>user\n测试<|im_end|>\n<|im_start|>assistant\n",prompt)
    }
}

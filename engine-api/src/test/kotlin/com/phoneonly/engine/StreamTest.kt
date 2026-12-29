package com.phoneonly.engine

import org.junit.Assert.*
import org.junit.Test

class StreamTest {
    private val token = GenerationEvent.Token("好")
    private val finish = GenerationEvent.Finished
    private val stop = GenerationEvent.Failed(EngineError.Cancelled)
    private fun verify(vararg events: GenerationEvent) = StreamCheck().run {
        events.forEach(::accept)
        complete()
    }
    @Test fun valid() {
        verify(token, finish)
        verify(stop)
        verify(token, GenerationEvent.Failed(EngineError.ConstraintTimeout))
    }
    @Test fun invalid() {
        listOf(listOf(token), listOf(finish), listOf(stop, token), listOf(token,finish,finish),
            listOf(stop, finish), listOf(token, GenerationEvent.Timings(1,1), finish)).forEach {
            assertThrows(IllegalStateException::class.java) { verify(*it.toTypedArray()) }
        }
    }
}

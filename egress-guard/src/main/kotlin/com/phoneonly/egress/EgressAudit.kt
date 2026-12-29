package com.phoneonly.egress

import java.util.concurrent.atomic.AtomicInteger

// The offline variant has no connector. Reject any requested destination before opening a socket.
class EgressAudit {
    private val rejected = AtomicInteger()
    val attempts get() = rejected.get()
    fun rejectConnection(): Nothing {
        rejected.incrementAndGet()
        throw SecurityException("离线版不支持网络连接")
    }
}

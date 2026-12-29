package com.phoneonly.egress

import org.junit.Test
import org.junit.Assert.*

class AuditTest {
    @Test fun deniedByDefault() {
        val guard = EgressAudit()
        assertEquals(0, guard.attempts)
        assertThrows(SecurityException::class.java) { guard.rejectConnection() }
        assertEquals(1, guard.attempts)
    }
}

package com.phoneonly.egress

import org.junit.Test
import org.junit.Assert.*

class AuditTest {
    @Test fun verifyTransmissionCounters() {
        val guard = EgressAudit()
        assertTrue(guard.noTransmission(101,101))
        assertFalse(guard.noTransmission(101,102))
        assertFalse(guard.noTransmission(-1,-1))
        assertFalse(guard.noTransmission(101,0))
        assertThrows(SecurityException::class.java) { guard.rejectConnection() }
        assertFalse(guard.noTransmission(101,101))
    }

    @Test fun deniedByDefault() {
        val guard = EgressAudit()
        assertEquals(0, guard.attempts)
        assertThrows(SecurityException::class.java) { guard.rejectConnection() }
        assertEquals(1, guard.attempts)
    }
}

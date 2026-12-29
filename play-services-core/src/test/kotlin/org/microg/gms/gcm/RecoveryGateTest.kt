/*
 * Modified by lavin33, 2026-12-04
 */
package org.microg.gms.gcm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecoveryGateTest {
    @Test
    fun noisyNetworkCannotPostponeOrBypassPendingRetry() {
        val gate = RecoveryGate()
        val first = gate.retryAt(1_000)
        assertEquals(6_000L, first)
        assertEquals(first, gate.retryAt(first - 1))
        assertTrue(gate.waiting(first - 1))
        assertFalse(gate.acceptManual(first - 1))
        assertFalse(gate.waiting(first))
        assertEquals(first + 10_000, gate.retryAt(first))
    }

    @Test
    fun prolongedFailuresCapAtTenMinutesAndSuccessRestoresInitialDelay() {
        val gate = RecoveryGate()
        var now = 0L
        repeat(100) { now = gate.retryAt(now) }
        assertEquals(now + 600_000, gate.retryAt(now))
        gate.recovered()
        assertFalse(gate.waiting(now))
        assertEquals(now + 5_000, gate.retryAt(now))
    }

    @Test
    fun manualRepeatCannotContinuouslyReplaceSocketEvenAcrossSuccess() {
        val gate = RecoveryGate()
        assertTrue(gate.acceptManual(1))
        gate.recovered()
        assertFalse(gate.acceptManual(10_000))
        assertTrue(gate.acceptManual(10_001))
    }

    @Test
    fun delayedWakeOnlyExpiresAnOutstandingResponse() {
        val deadline = 1_000L + RecoveryGate.RESPONSE_TIMEOUT
        assertFalse(RecoveryGate.expired(deadline, deadline - 1))
        assertTrue(RecoveryGate.expired(deadline, deadline))
        assertTrue(RecoveryGate.expired(deadline, deadline + 3_600_000))
        assertFalse(RecoveryGate.expired(0, deadline + 3_600_000))
    }
}

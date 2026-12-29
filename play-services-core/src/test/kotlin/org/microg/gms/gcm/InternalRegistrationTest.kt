/*
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */
package org.microg.gms.gcm

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class InternalRegistrationTest {
    private fun response(code: Int, value: String? = null) = RegisterResponse().apply {
        status = code
        token = value
    }

    @Test fun rejectedCertificationStopsQueuedCallsButNotAccountMessaging() = runBlocking {
        var time = 0L
        val certification = RegistrationGate { time }
        val account = RegistrationGate { time }
        val pending = CompletableDeferred<RegisterResponse>()
        val failures = mutableListOf<Int>()
        var calls = 0
        val waiting = List(4) {
            async(start = CoroutineStart.UNDISPATCHED) {
                certification.attempt({ status, _, _ -> failures.add(status) }) {
                    calls++
                    pending.await()
                }
            }
        }
        assertEquals("account", account.attempt({ _, _, _ -> error("unexpected") }) { response(200, "account") })
        pending.complete(response(400, "not a successful registration"))
        for (job in waiting) assertNull(job.await())
        assertEquals(1, calls)
        assertEquals(listOf(400), failures)
        time = 3_599_999L
        assertNull(certification.attempt({ _, _, _ -> }) { error("early retry") })
        time++
        assertEquals("new", certification.attempt({ _, _, _ -> }) { response(200, "new") })
    }

    @Test fun failedOrIncompleteRegistrationNeverSuppliesADeviceKeyRequest() = runBlocking {
        val failures = mutableListOf<Int>()
        for (result in listOf(response(200), response(200, " "), response(200, "bad").apply { error = "denied" })) {
            val gate = RegistrationGate { 0 }
            assertNull(gate.attempt({ code, _, _ -> failures.add(code) }) { result })
            assertNull(gate.attempt({ _, _, _ -> }) { error("unexpected retry") })
        }
        assertEquals(listOf(200, 200, 200), failures)
    }

    @Test fun unavailableCheckinDoesNotBlockNextEligibleAttemptAndSuccessResetsBackoff() = runBlocking {
        var now = 0L
        val gate = RegistrationGate { now }
        val failures = mutableListOf<Int>()
        val failed: (Int, Long, String) -> Unit = { code, _, _ -> failures.add(code) }
        assertNull(gate.attempt(failed) { null })
        assertNull(gate.attempt(failed) { throw IOException() })
        now += 60_000
        assertNull(gate.attempt(failed) { response(503) })
        now += 60_000
        assertNull(gate.attempt(failed) { error("backoff should have doubled") })
        now += 60_000
        assertEquals("recovered", gate.attempt(failed) { response(200, "recovered") })
        assertNull(gate.attempt(failed) { response(500) })
        now += 60_000
        assertEquals("ready", gate.attempt(failed) { response(200, "ready") })
        assertEquals(listOf(0, 503, 500), failures)
    }

    @Test fun serverDelayWinsOverLocalCapAndCannotWrap() {
        val retry = RegistrationRetry()
        retry.failed(1000, 429, 7200)
        assertFalse(retry.ready(7_200_999))
        assertTrue(retry.ready(7_201_000))
        retry.failed(7_201_000, 503, Long.MAX_VALUE)
        assertFalse(retry.ready(7_201_001))
        retry.succeeded()
        assertTrue(retry.ready(7_201_001))
    }

    @Test fun scopeRejectionSurvivesRestartButExpiresAndHonorsLongerServerDelay() {
        val day = 86_400_000L
        val rejected = 1000L
        assertFalse(certificationPaused(rejected, 0L, 0L))
        assertTrue(certificationPaused(rejected + day - 1, rejected, -1L))
        assertFalse(certificationPaused(rejected + day, rejected, -1L))
        assertTrue(certificationPaused(rejected + day, rejected, 90_000L))
        assertFalse(certificationPaused(rejected + 90_000_000L, rejected, 90_000L))
        assertFalse(certificationPaused(rejected - 1, rejected, Long.MAX_VALUE))
    }

    @Test fun rejectionReasonDoesNotExposeServerText() {
        val rejected = response(400).apply { error = "INVALID_PARAMETERS" }
        assertEquals("INVALID_PARAMETERS", registrationFailure(rejected))
        rejected.error = "INVALID_PARAMETERS\nextra information"
        assertEquals("UNKNOWN_ERROR", registrationFailure(rejected))
        rejected.error = "Unsupported scope for private client"
        assertEquals("UNSUPPORTED_SCOPE", registrationFailure(rejected))
        rejected.error = "Missing scope for private client"
        assertEquals("MISSING_SCOPE", registrationFailure(rejected))
        rejected.error = "Invalid scope for private client"
        assertEquals("INVALID_SCOPE", registrationFailure(rejected))
        rejected.error = "Scope error for private client"
        assertEquals("SCOPE_ERROR", registrationFailure(rejected))
        rejected.error = "unexpected private value"
        assertEquals("UNKNOWN_ERROR", registrationFailure(rejected))
        rejected.error = GcmConstants.ERROR_INVALID_FID
        assertEquals("INVALID_FID", registrationFailure(rejected))
        assertEquals("CONNECTION_ERROR", registrationFailure(null))
    }

    @Test fun diagnosticLabelsDistinguishInternalScopesFromClientFailures() {
        val cert = InternalRegistration.CERTIFICATION
        val account = InternalRegistration.ACCOUNT
        val lock = InternalRegistration.SCREEN_LOCK
        assertEquals(TransportEvent.CERT_SCOPE_REJECTED, cert.failureEvent(400, -1, "INVALID_SCOPE"))
        assertEquals(TransportEvent.CERT_REGISTRATION_FAILED, cert.failureEvent(400, -1, "MISSING_SCOPE"))
        assertEquals(TransportEvent.ACCOUNT_REGISTRATION_FAILED, account.failureEvent(400, -1, "INVALID_SCOPE"))
        assertEquals(TransportEvent.LOCK_REGISTRATION_THROTTLED, lock.failureEvent(429, 0, "UNKNOWN_ERROR"))
        assertEquals(TransportEvent.CERT_REGISTRATION_THROTTLED, cert.failureEvent(400, 3, "UNKNOWN_ERROR"))
        assertEquals(TransportEvent.REGISTER_FAILED, TransportEvent.decode("REGISTER_FAILED"))
    }
}

/*
 * Copyright (C) 2026 lavin33
 * SPDX-License-Identifier: Apache-2.0
 * Written by lavin33, 2026-12-04
 * Modified by lavin33, 2026-12-04
 */
package org.microg.gms.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.microg.gms.accountaction.AuthError
import org.microg.gms.common.NotOkayException

class AuthDiagnosticsTest {
    @Test fun aCachedEntryIsNotNecessarilyUsable() {
        val now = 1_700_000_000L
        assertEquals(AuthEvent.CACHE_MISS, AuthPolicy.cache(null, now + 500, now))
        assertEquals(AuthEvent.CACHE_MISS, AuthPolicy.cache(" ", now + 500, now))
        assertEquals(AuthEvent.CACHE_EXPIRED, AuthPolicy.cache("cached", -1, now))
        assertEquals(AuthEvent.CACHE_EXPIRED, AuthPolicy.cache("cached", now + 300, now))
        assertEquals(AuthEvent.CACHE_HIT, AuthPolicy.cache("cached", now + 301, now))
    }

    @Test fun consentWinsOverAValidLookingResponse() {
        val response = AuthResponse().apply { auth = "sample" }
        assertEquals(AuthEvent.RENEWED, AuthPolicy.result(response))
        for (advice in listOf("consent", "remote_consent")) {
            response.issueAdvice = advice
            assertEquals(AuthEvent.CONSENT_REQUIRED, AuthPolicy.result(response))
        }
        response.issueAdvice = null
        response.auth = "  "
        assertEquals(AuthEvent.UNKNOWN_ERROR, AuthPolicy.result(response))
        response.consentDataBase64 = "sample"
        assertEquals(AuthEvent.CONSENT_REQUIRED, AuthPolicy.result(response))
    }

    @Test fun aChallengeCannotRedirectConsentCookiesToAnotherOrigin() {
        assertTrue(AuthPolicy.trustedConsentUrl("https://accounts.google.com/o/oauth2/consent?request=sample"))
        for (url in listOf(
            null, "not a URL", "intent://accounts.google.com", "http://accounts.google.com",
            "https://accounts.google.com.example.org", "https://accounts.google.com@example.org",
            "https://example.org@accounts.google.com", "https://accounts.google.com:444"
        )) {
            assertFalse(AuthPolicy.trustedConsentUrl(url))
        }
    }

    @Test fun outagesAndThrottlingCannotStartAccountRecovery() {
        for (status in listOf(408, 429, 500, 503)) {
            val transient = NotOkayException(status, "Error=BadAuthentication")
            val error = AuthError.fromRejection(transient)
            assertEquals("ServiceUnavailable", error.status)
            assertEquals(AuthEvent.SERVICE_UNAVAILABLE, AuthEvent.rejection(error.status))
        }
        val rejected = AuthError.fromRejection(NotOkayException(403, "Error=BadAuthentication"))
        assertEquals(AuthEvent.REAUTH_REQUIRED, AuthEvent.rejection(rejected.status))
        assertEquals(AuthEvent.DEVICE_REQUIRED, AuthEvent.rejection("DeviceManagementScreenlockRequired"))
    }

    @Test fun unrecognizedErrorsDoNotEscapeIntoDiagnostics() {
        val body = "Error=sensitive detail\nUrl=https://example.invalid/private"
        val rejection = NotOkayException(403, body)
        val error = AuthError.fromRejection(rejection)
        assertEquals(AuthEvent.UNKNOWN_ERROR, AuthEvent.rejection(error.status))
        assertFalse(rejection.toString().contains("sensitive"))
        assertFalse(error.toString().contains("private"))
    }

    @Test fun localBlockersAndInvalidationAreNotFailedRenewals() {
        val history = AuthHistory()
        history.accept(AuthStage.LOCAL, AuthObservation(AuthEvent.MISSING_CREDENTIAL, 3))
        history.accept(AuthStage.CACHE, AuthObservation(AuthEvent.INVALIDATED, 2))
        history.accept(AuthStage.LOCAL, AuthObservation(AuthEvent.NOT_VISIBLE, 1))
        val state = history.snapshot()
        assertEquals(AuthEvent.MISSING_CREDENTIAL, state.latest?.event)
        assertEquals(AuthEvent.INVALIDATED, state.cache?.event)
        assertNull(state.failure)
        assertEquals(0L, state.success)
    }

    @Test fun cacheBurstsDoNotHideTheLastNetworkResultsOrReorderEventsOnClockChanges() {
        val history = AuthHistory()
        repeat(14) { history.accept(AuthStage.CACHE, AuthObservation(AuthEvent.CACHE_HIT, 100L - it)) }
        history.accept(AuthStage.SUCCESS, AuthObservation(AuthEvent.RENEWED, 80))
        history.accept(AuthStage.FAILURE, AuthObservation(AuthEvent.REAUTH_REQUIRED, 79))
        history.accept(AuthStage.FAILURE, AuthObservation(AuthEvent.CONSENT_REQUIRED, 200))
        history.accept(AuthStage.SUCCESS, AuthObservation(AuthEvent.RENEWED, 199))
        val state = history.snapshot()
        assertEquals((100L downTo 89L).toList(), state.history.map { it.time })
        assertEquals(80L, state.success)
        assertEquals(AuthObservation(AuthEvent.REAUTH_REQUIRED, 79L), state.failure)
        assertEquals(AuthObservation(AuthEvent.CACHE_HIT, 100L), state.cache)
    }
}

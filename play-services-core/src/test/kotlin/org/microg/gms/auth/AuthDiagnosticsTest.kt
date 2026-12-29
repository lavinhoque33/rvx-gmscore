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
            assertEquals(AuthEvent.REMOTE_CONSENT_REQUIRED, AuthPolicy.result(response))
        }
        response.issueAdvice = null
        response.auth = "  "
        assertEquals(AuthEvent.UNKNOWN_ERROR, AuthPolicy.result(response))
        response.consentDataBase64 = "sample"
        assertEquals(AuthEvent.REMOTE_CONSENT_REQUIRED, AuthPolicy.result(response))
        assertEquals(AuthEvent.REMOTE_CONSENT_REQUIRED, AuthEvent.rejection(AuthError.CONSENT))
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

    @Test fun decisionMetadataIsAllOrNothingAndAcceptsOnlyFixedValues() {
        assertEquals(AuthDecision(AuthRoute.IDENTITY, true, false), AuthDecision.decode("IDENTITY", "1", "0"))
        assertEquals(AuthDecision(AuthRoute.DIRECT, false, true), AuthDecision.decode("DIRECT", "0", "1"))
        assertNull(AuthDecision.decode(null, null, null))
        assertNull(AuthDecision.decode("private text", "0", "1"))
        assertNull(AuthDecision.decode("DIRECT", "1", null))
        assertNull(AuthDecision.decode("DIRECT", "2", "1"))
        assertNull(AuthDecision.decode("SIGN_IN", "0", "1 private text"))
    }

    @Test fun legacyDecisionsDoNotAcquireInventedRequestDetails() {
        val legacy = AuthDecision(AuthRoute.IDENTITY, false, false)
        assertEquals(legacy, AuthDecision.decode("IDENTITY", "0", "0", null, null, null, null))

        val compound = RequestInfo(RequestFamily.OAUTH, 4, true, GrantRelation.DIFFERENT_SCOPES)
        val decoded = AuthDecision.decode("IDENTITY", "0", "0", "OAUTH", "4", "1", "DIFFERENT_SCOPES")
        assertEquals(legacy.copy(request = compound), decoded)
        val history = AuthHistory()
        history.accept(AuthStage.SUCCESS, AuthObservation(AuthEvent.RENEWED, 42, decoded))
        assertEquals(compound, history.snapshot().latest?.decision?.request)
        assertEquals(42L, history.snapshot().success)
    }

    @Test fun invalidRequestFieldsCannotFabricateComparisonsOrEraseLegacyDecisions() {
        fun decode(
            family: String? = "OAUTH", count: String? = "2", delegated: String? = "0", relation: String? = "MATCHING"
        ) = AuthDecision.decode("DIRECT", "1", "1", family, count, delegated, relation)

        val base = AuthDecision(AuthRoute.DIRECT, true, true)
        for (bad in listOf(null, "", "unknown")) {
            assertEquals(base, decode(family = bad))
            assertEquals(base, decode(relation = bad))
            assertEquals(base, decode(delegated = bad))
        }
        assertEquals(base, decode(delegated = "2"))
        for (bad in listOf("-1", "101", "4294967296", "1.2", "2 scopes", "")) {
            assertEquals(base, decode(count = bad))
        }
        for (count in listOf(null, 0, 100)) {
            val request = RequestInfo(RequestFamily.OAUTH, count, false, GrantRelation.MATCHING)
            assertEquals(base.copy(request = request), decode(count = count?.toString()))
        }
    }

    @Test fun ambiguousLegacyConsentDoesNotClaimARejectedRenewal() {
        val history = AuthHistory()
        val legacy = AuthObservation(AuthEvent.valueOf("CONSENT_REQUIRED"), 10)
        history.accept(AuthStage.LOCAL, legacy)
        assertEquals(legacy, history.snapshot().latest)
        assertNull(history.snapshot().latest?.decision)
        assertNull(history.snapshot().failure)
        val rejected = AuthObservation(AuthEvent.REMOTE_CONSENT_REQUIRED, 9)
        history.accept(AuthStage.FAILURE, rejected)
        assertEquals(rejected, history.snapshot().failure)
        assertEquals(legacy, history.snapshot().latest)
    }

    @Test fun reviewOutcomesCannotBecomeRenewalsOrAuthenticationAttempts() {
        for (event in listOf(
            AuthEvent.REVIEW_APPROVED, AuthEvent.REVIEW_NOT_SAVED, AuthEvent.REVIEW_EXPIRED,
            AuthEvent.REVIEW_REPLACED, AuthEvent.REVIEW_REJECTED, AuthEvent.REVIEW_FAILED
        )) {
            for (stage in AuthStage.entries) {
                val history = AuthHistory()
                val review = AuthObservation(event, 10)
                history.accept(stage, review)
                val state = history.snapshot()
                assertEquals(review, state.review)
                assertEquals(listOf(review), state.history)
                assertNull(state.latest)
                assertNull(state.notification)
                assertNull(state.cache)
                assertNull(state.failure)
                assertEquals(0L, state.success)
            }
        }
    }

    @Test fun newestInsertedReviewSurvivesCacheChurnAndClockRollback() {
        val history = AuthHistory()
        repeat(15) { history.accept(AuthStage.CACHE, AuthObservation(AuthEvent.CACHE_HIT, 30L - it)) }
        val saved = AuthObservation(AuthEvent.REVIEW_APPROVED, 15)
        history.accept(AuthStage.REVIEW, saved)
        history.accept(AuthStage.REVIEW, AuthObservation(AuthEvent.REVIEW_EXPIRED, 100))
        val state = history.snapshot()
        assertEquals(saved, state.review)
        assertEquals(state.cache, state.latest)
        assertTrue(state.history.all { it.event == AuthEvent.CACHE_HIT })
    }

    @Test fun reviewBurstKeepsIndependentOlderSummariesAndRecentInsertionOrder() {
        val history = AuthHistory()
        val expired = AuthObservation(AuthEvent.REVIEW_EXPIRED, 1)
        val denied = AuthObservation(AuthEvent.REVIEW_REJECTED, 2)
        history.accept(AuthStage.REVIEW, expired)
        repeat(14) { history.accept(AuthStage.REVIEW, denied) }
        val blocked = AuthObservation(AuthEvent.NOTIFICATION_BLOCKED, 3)
        val attempt = AuthObservation(AuthEvent.LOCAL_PERMISSION_REQUIRED, 4)
        val failure = AuthObservation(AuthEvent.NETWORK_ERROR, 5)
        val cache = AuthObservation(AuthEvent.CACHE_MISS, 6)
        history.accept(AuthStage.NOTIFICATION, blocked)
        history.accept(AuthStage.LOCAL, attempt)
        history.accept(AuthStage.FAILURE, failure)
        history.accept(AuthStage.CACHE, cache)
        history.accept(AuthStage.SUCCESS, AuthObservation(AuthEvent.RENEWED, 7))

        val state = history.snapshot()
        assertEquals(listOf(expired, denied), state.history.take(2))
        assertEquals(expired, state.review)
        assertEquals(blocked, state.notification)
        assertEquals(attempt, state.latest)
        assertEquals(failure, state.failure)
        assertEquals(cache, state.cache)
        assertEquals(7L, state.success)
    }

    @Test fun suppressionBurstCannotDisplacePermissionDecisionOrCreateRenewal() {
        val history = AuthHistory()
        repeat(15) { history.accept(AuthStage.FAILURE, AuthObservation(AuthEvent.NOTIFICATION_BLOCKED, 30L - it)) }
        val permission = AuthObservation(AuthEvent.LOCAL_PERMISSION_REQUIRED, 15)
        history.accept(AuthStage.LOCAL, permission)
        history.accept(AuthStage.LOCAL, AuthObservation(AuthEvent.TOKEN_WITHHELD, 14))
        val state = history.snapshot()
        assertEquals(30L, state.notification?.time)
        assertEquals(permission, state.latest)
        assertTrue(state.history.all { it.event == AuthEvent.NOTIFICATION_BLOCKED })
        assertNull(state.failure)
        assertEquals(0L, state.success)
    }

    @Test fun successfulRenewalSupersedesOldDecisionButKeepsPastSuppressionAndRejectionSeparate() {
        val history = AuthHistory()
        val success = AuthObservation(AuthEvent.RENEWED, 20)
        history.accept(AuthStage.SUCCESS, success)
        repeat(14) { history.accept(AuthStage.CACHE, AuthObservation(AuthEvent.CACHE_MISS, 19L - it)) }
        val suppressed = AuthObservation(AuthEvent.NOTIFICATION_BLOCKED, 5)
        history.accept(AuthStage.LOCAL, suppressed)
        val rejected = AuthObservation(AuthEvent.REMOTE_CONSENT_REQUIRED, 4)
        history.accept(AuthStage.FAILURE, rejected)
        val state = history.snapshot()
        assertEquals(success, state.latest)
        assertEquals(rejected, state.failure)
        assertEquals(suppressed, state.notification)
        assertFalse(state.history.contains(suppressed))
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

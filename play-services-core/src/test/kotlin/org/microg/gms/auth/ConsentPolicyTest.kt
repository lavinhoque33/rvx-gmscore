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
import org.junit.Assert.fail
import org.junit.Test
import org.microg.gms.accountaction.AuthError
import org.microg.gms.auth.ConsentPolicy.Action
import java.io.IOException

class ConsentPolicyTest {
    private class Grant(var allowed: Boolean = false, val request: (Boolean) -> String?) : ConsentPolicy.Permission {
        var revoked = false

        val reviews = mutableListOf<AuthEvent>()
        var covered = true

        override fun report(result: AuthEvent) {
            reviews.add(result)
        }

        override fun commit(response: AuthResponse): ConsentPolicy.Commit {
            if (revoked) return ConsentPolicy.Commit.DENIED
            if (!covered) return ConsentPolicy.Commit.INCOMPLETE
            allowed = true
            return ConsentPolicy.Commit.SAVED
        }

        var advice: String? = null

        override fun requestToken(legacy: Boolean) = AuthResponse().apply {
            auth = request(legacy)
            issueAdvice = advice
        }
    }

    @Test
    fun approvedRequestsUseTheirOwnTokenMode() {
        val direct = Grant { legacy -> if (legacy) null else "direct" }
        val account = Grant { legacy -> if (legacy) "account" else null }

        assertEquals("direct", ConsentPolicy.approve(direct, false).auth)
        assertEquals("account", ConsentPolicy.approve(account, true).auth)
        assertTrue(direct.allowed)
        assertTrue(account.allowed)
        assertEquals(listOf(AuthEvent.REVIEW_APPROVED), direct.reviews)
        assertEquals(listOf(AuthEvent.REVIEW_APPROVED), account.reviews)
    }

    @Test
    fun partialTokenIsNotReportedAsSavedPermission() {
        val grant = Grant { "limited" }.apply { covered = false }
        assertEquals("limited", ConsentPolicy.approve(grant, false).auth)
        assertFalse(grant.allowed)
        assertEquals(listOf(AuthEvent.REVIEW_NOT_SAVED), grant.reviews)
    }

    @Test
    fun absentTokensNeverSucceedOrChangePreviousAccess() {
        for (existing in listOf(false, true)) {
            for (token in listOf(null, "", " \t")) {
                val grant = Grant(existing) { token }
                assertEquals("Unknown", failure(grant))
                assertEquals(existing, grant.allowed)
            }
        }
    }

    @Test
    fun failedRequestsRollBackOnlyNewGrants() {
        for (existing in listOf(false, true)) {
            val grant = Grant(existing) { throw IOException() }
            try {
                ConsentPolicy.approve(grant, false)
                fail("Expected request failure")
            } catch (_: IOException) {
                assertEquals(existing, grant.allowed)
                assertEquals(listOf(AuthEvent.REVIEW_FAILED), grant.reviews)
            }
        }
    }

    @Test
    fun pendingRemoteConsentIsNeitherACompletedGrantNorAToken() {
        val grant = Grant { "sample" }.apply { advice = "remote_consent" }
        val challenge = ConsentPolicy.approve(grant, true)
        assertEquals("remote_consent", challenge.issueAdvice)
        assertNull(challenge.auth)
        assertFalse(grant.allowed)
        assertEquals(listOf(AuthEvent.REVIEW_FAILED), grant.reviews)
    }

    @Test
    fun aSilentRequestCannotUseAnotherRequestsUnfinishedApproval() {
        lateinit var grant: Grant
        grant = Grant {
            assertFalse(grant.allowed)
            "approved"
        }
        assertEquals("approved", ConsentPolicy.approve(grant, false).auth)
        assertTrue(grant.allowed)
    }

    @Test
    fun revocationDuringRequestBlocksDelivery() {
        lateinit var grant: Grant
        grant = Grant(true) {
            grant.allowed = false
            grant.revoked = true
            "unavailable"
        }
        assertEquals("AccessDenied", failure(grant))
        assertEquals(listOf(AuthEvent.REVIEW_FAILED), grant.reviews)
        assertFalse(grant.allowed)
    }

    private fun failure(grant: Grant): String {
        try {
            ConsentPolicy.approve(grant, true)
        } catch (error: AuthError) {
            return error.status
        }
        throw AssertionError("Authorization should have failed")
    }

    @Test
    fun accountFailuresDoNotPromptForUnrelatedPermissions() {
        fun action(code: String) = ConsentPolicy.action(AuthError.fromBody("Error=$code"))

        assertEquals(Action.REPAIR, action("BadAuthentication"))
        assertEquals(Action.REPAIR, action("NeedsBrowser"))
        assertEquals(Action.ASK, action("NeedPermission"))
        assertEquals(Action.RETRY, action("ServiceUnavailable"))
        assertEquals(Action.RETRY, action("NetworkError"))
        assertEquals(Action.BAD_REQUEST, action("AccountNotPresent"))
        assertEquals(Action.BAD_REQUEST, action("InvalidScope"))
        assertEquals(Action.DENIED, action("AccessDenied"))
        assertEquals(Action.INVALID_RESPONSE, action("AccountDeleted"))
        assertEquals(Action.INVALID_RESPONSE, action("Unknown"))
    }
}

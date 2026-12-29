/*
 * Copyright (C) 2026 lavin33
 * SPDX-License-Identifier: Apache-2.0
 * Written by lavin33, 2026-12-04
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.auth.signin

import com.google.android.gms.common.api.CommonStatusCodes
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.microg.gms.accountaction.AuthError
import org.microg.gms.auth.credentials.identity.verifiedScopes
import java.io.IOException

class SignInFailureTest {
    @Test
    fun typedRejectionsAreNotTransportErrorsOrImplicitConsent() {
        fun failure(code: String) = SignInFailure.from(AuthError.fromBody("Error=$code\nUrl=ignored"))

        assertEquals(SignInFailure.CONSENT, failure("NeedPermission"))
        assertEquals(SignInFailure.REAUTH, failure("BadAuthentication"))
        assertEquals(CommonStatusCodes.SIGN_IN_REQUIRED, failure("NeedsBrowser").status)
        assertEquals(CommonStatusCodes.INVALID_ACCOUNT, failure("AccountNotPresent").status)
        assertEquals(CommonStatusCodes.ERROR, failure("AccessDenied").status)
        assertEquals(CommonStatusCodes.NETWORK_ERROR, failure("ServiceUnavailable").status)
        assertEquals(CommonStatusCodes.NETWORK_ERROR, SignInFailure.from(IOException()).status)
        assertEquals(CommonStatusCodes.DEVELOPER_ERROR, failure("InvalidScope").status)
        assertEquals(CommonStatusCodes.INTERNAL_ERROR, failure("Other").status)
    }

    @Test(expected = CancellationException::class)
    fun cancellationIsNotAServiceFailure() {
        SignInFailure.from(CancellationException())
    }

    @Test
    fun consentAdviceWinsEvenWhenResponseIncludesAToken() {
        assertEquals(SignInFailure.CONSENT, rejection { requireSilentToken("value", "remote_consent") })
        assertEquals(SignInFailure.UNKNOWN, rejection { requireSilentToken(" ", null) })
        assertEquals("value", requireSilentToken("value", "stored"))
    }

    @Test
    fun verificationRequiresGrantEvidenceAndPreservesPartialResults() {
        assertEquals(SignInFailure.UNKNOWN, rejection { verifiedScopes(null) })
        assertEquals(SignInFailure.UNKNOWN, rejection { verifiedScopes(" ") })
        assertEquals(listOf("profile"), verifiedScopes("profile"))
    }

    @Test
    fun accountSelectionRequiresTheActualRequestedGrants() {
        val requested = listOf("email", "profile")
        assertFalse(hasGrants(null, requested))
        assertFalse(hasGrants("email", requested))
        assertFalse(hasGrants("email profile.extra", requested))
        assertTrue(hasGrants("profile email openid", requested))
    }

    private fun rejection(action: () -> Unit): SignInFailure {
        try {
            action()
        } catch (error: Exception) {
            return SignInFailure.from(error)
        }
        throw AssertionError("Expected a rejected response")
    }
}

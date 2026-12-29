/*
 * Copyright (C) 2026 lavin33
 * SPDX-License-Identifier: Apache-2.0
 * Written by lavin33, 2026-12-04
 * Modified by lavin33, 2026-12-04
 */
package org.microg.gms.auth

import java.net.URI
import java.net.URISyntaxException

/** Decisions are made before storing a response, never from the mere presence of an AccountManager entry. */
internal object AuthPolicy {
    @JvmStatic
    fun cache(token: String?, expires: Long, now: Long): AuthEvent = when {
        token.isNullOrBlank() -> AuthEvent.CACHE_MISS
        expires <= now + 300L -> AuthEvent.CACHE_EXPIRED
        else -> AuthEvent.CACHE_HIT
    }

    // Only the Google consent origin can receive the WebView cookies. Recovery never uses a response URL.
    fun trustedConsentUrl(url: String?): Boolean {
        if (url == null) return false
        val uri = try {
            URI(url)
        } catch (_: URISyntaxException) {
            return false
        }
        return uri.scheme == "https" && uri.host == "accounts.google.com" && uri.rawUserInfo == null &&
            (uri.port == -1 || uri.port == 443)
    }

    @JvmStatic
    fun result(response: AuthResponse): AuthEvent = when {
        response.issueAdvice == "consent" || response.issueAdvice == "remote_consent" ->
            AuthEvent.REMOTE_CONSENT_REQUIRED
        !response.auth.isNullOrBlank() -> AuthEvent.RENEWED
        !response.consentDataBase64.isNullOrBlank() || !response.scopeConsentDetails.isNullOrBlank() ->
            AuthEvent.REMOTE_CONSENT_REQUIRED
        else -> AuthEvent.UNKNOWN_ERROR
    }
}

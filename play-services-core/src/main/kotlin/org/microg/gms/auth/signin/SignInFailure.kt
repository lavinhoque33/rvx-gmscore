/*
 * Copyright (C) 2026 lavin33
 * SPDX-License-Identifier: Apache-2.0
 * Written by lavin33, 2026-12-04
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.auth.signin

import com.google.android.gms.common.api.CommonStatusCodes
import kotlinx.coroutines.CancellationException
import org.microg.gms.accountaction.AuthError
import org.microg.gms.accountaction.DEVICE_MANAGEMENT_ADMIN_PENDING_APPROVAL
import org.microg.gms.accountaction.DEVICE_MANAGEMENT_REQUIRED
import org.microg.gms.accountaction.DEVICE_MANAGEMENT_SCREENLOCK_REQUIRED
import org.microg.gms.common.NotOkayException
import java.io.IOException

internal enum class SignInFailure(val status: Int) {
    REAUTH(CommonStatusCodes.SIGN_IN_REQUIRED),
    CONSENT(CommonStatusCodes.SIGN_IN_REQUIRED),
    MISSING(CommonStatusCodes.INVALID_ACCOUNT),
    TRANSIENT(CommonStatusCodes.NETWORK_ERROR),
    DENIED(CommonStatusCodes.ERROR),
    INVALID(CommonStatusCodes.DEVELOPER_ERROR),
    UNKNOWN(CommonStatusCodes.INTERNAL_ERROR);

    fun reject(): Nothing = throw Rejection(this)

    private class Rejection(val failure: SignInFailure) : Exception()

    companion object {
        fun from(error: Exception): SignInFailure = when (error) {
            is CancellationException -> throw error
            is Rejection -> error.failure
            is NotOkayException -> classify(AuthError.fromRejection(error))
            is AuthError -> classify(error)
            is IOException -> TRANSIENT
            is SecurityException -> DENIED
            else -> UNKNOWN
        }

        private fun classify(error: AuthError) = when (error.status) {
            AuthError.REAUTH -> REAUTH
            AuthError.CONSENT -> CONSENT
            "AccountNotPresent", "AccountDeleted" -> MISSING
            "NetworkError", "ServiceUnavailable" -> TRANSIENT
            DEVICE_MANAGEMENT_ADMIN_PENDING_APPROVAL, DEVICE_MANAGEMENT_REQUIRED,
            DEVICE_MANAGEMENT_SCREENLOCK_REQUIRED, "AccountDisabled", "AccessDenied", "ServiceDisabled" -> DENIED
            "InvalidScope", "BadRequest" -> INVALID
            else -> UNKNOWN
        }
    }
}

internal fun hasGrants(granted: String?, requested: List<String>): Boolean {
    if (granted.isNullOrBlank()) return false
    return granted.split(' ').containsAll(requested)
}

internal fun requireSilentToken(token: String?, advice: String?): String {
    if (advice == "remote_consent" || advice == "consent") SignInFailure.CONSENT.reject()
    if (token.isNullOrBlank()) SignInFailure.UNKNOWN.reject()
    return token
}

/*
 * Copyright (C) 2026 lavin33
 * SPDX-License-Identifier: Apache-2.0
 * Written by lavin33, 2026-12-04
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.accountaction

import java.io.IOException

internal const val BAD_AUTHENTICATION = "BadAuthentication"

// Never forward an arbitrary server field or the response body to an app.
class AuthError private constructor(val status: String) : IOException(status) {
    companion object {
        const val REAUTH = "NeedsBrowser"
        const val CONSENT = "NeedPermission"

        @JvmStatic
        fun consentData(body: String?): String? = body?.let { field(it, "ConsentDataBase64") }

        @JvmStatic
        fun fromBody(body: String?): AuthError = AuthError(
            when (val code = authErrorCode(body).orEmpty()) {
                BAD_AUTHENTICATION -> REAUTH
                CONSENT, "ServiceUnavailable", "NetworkError", "AccountDisabled", "AccountDeleted",
                "ServiceDisabled", "BadRequest", "InvalidScope", "AccessDenied" -> code
                "Error 500", "InternalError" -> "ServiceUnavailable"
                else -> "Unknown"
            }
        )
    }
}

internal fun authErrorCode(body: String?): String? {
    val text = body?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if ('=' !in text && '\n' !in text && '\r' !in text) return text

    return field(text, "Error")
}

private fun field(text: String, name: String): String? {
    var value: String? = null
    for (line in text.lineSequence()) {
        val separator = line.indexOf('=')
        if (separator < 0 || line.substring(0, separator).trim() != name) continue
        if (value != null) return null
        value = line.substring(separator + 1).trim()
    }
    return value?.takeIf { it.isNotEmpty() }
}

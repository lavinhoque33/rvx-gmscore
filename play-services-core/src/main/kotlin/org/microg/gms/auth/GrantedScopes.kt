/*
 * Copyright (C) 2026 lavin33
 * SPDX-License-Identifier: Apache-2.0
 * Written by lavin33, 2026-12-04
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.auth

import java.security.MessageDigest

internal object GrantedScopes {
    private val whitespace = Regex("\\s+")

    @JvmStatic
    fun normalize(metadata: String?): String? = metadata?.trim()?.removePrefix("oauth2:")?.trim()
        ?.takeIf { it.isNotEmpty() }?.split(whitespace)?.distinct()?.joinToString(" ")

    // AccountManager can replace or invalidate tokens independently of user data. Never duplicate a bearer token
    // in user data or accept grants from a different generation of the same account/package/service entry.
    @JvmStatic
    fun encode(token: String?, metadata: String?): String? {
        if (token == null) return null
        val scopes = normalize(metadata) ?: return null
        return fingerprint(token) + scopes
    }

    @JvmStatic
    fun decode(token: String, entry: String?): String? {
        if (entry == null) return null
        val prefix = fingerprint(token)
        if (!entry.startsWith(prefix)) return null
        return normalize(entry.substring(prefix.length))
    }

    private fun fingerprint(token: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(token.toByteArray())
        val hex = "0123456789abcdef"
        return buildString(65) {
            for (byte in digest) {
                append(hex[(byte.toInt() and 255) ushr 4])
                append(hex[byte.toInt() and 15])
            }
            append(':')
        }
    }
}

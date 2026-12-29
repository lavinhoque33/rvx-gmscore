/*
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.auth.credentials.identity

import com.google.android.gms.common.api.CommonStatusCodes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException

internal fun <T : Any, A : Any> signOutOptions(
    target: A, remembered: List<T>, explicit: T?, owner: (T) -> A?
): List<T?> = buildList {
    for (option in remembered) {
        val account = owner(option)
        if (account == null || account == target) add(option)
    }
    if (explicit != null && (owner(explicit) ?: target) == target) add(explicit)
    if (isEmpty()) add(null)
}

/** Snapshot before any invalidation: grants may share an AccountManager token. */
internal suspend fun <T> revokeGrants(
    grants: List<T>,
    tokensFor: (T) -> Iterable<String>,
    revoke: suspend (String) -> Int,
    clearLocal: (T) -> Unit
): Int {
    val tokens = linkedSetOf<String>()
    var status = CommonStatusCodes.SIGN_IN_REQUIRED
    try {
        for (grant in grants) {
            try {
                tokensFor(grant).filterTo(tokens) { it.isNotBlank() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: RuntimeException) {
                status = CommonStatusCodes.INTERNAL_ERROR
            }
        }
    } finally {
        if (!clearGrants(grants, clearLocal)) status = CommonStatusCodes.INTERNAL_ERROR
    }

    for (token in tokens) {
        currentCoroutineContext().ensureActive()
        try {
            if (revoke(token) != 200) {
                status = CommonStatusCodes.INTERNAL_ERROR
            } else if (status == CommonStatusCodes.SIGN_IN_REQUIRED) {
                status = CommonStatusCodes.SUCCESS
            }
        } catch (_: IOException) {
            status = CommonStatusCodes.NETWORK_ERROR
        }
    }
    return status
}

internal fun <T> clearGrants(grants: List<T>, clearLocal: (T) -> Unit): Boolean {
    var cleared = true
    for (grant in grants) {
        try {
            clearLocal(grant)
        } catch (e: CancellationException) {
            throw e
        } catch (_: RuntimeException) {
            cleared = false
        }
    }
    return cleared
}

internal inline fun clearCachedToken(token: String?, invalidate: (String) -> Unit): Int {
    if (token.isNullOrBlank()) return CommonStatusCodes.DEVELOPER_ERROR
    return try {
        invalidate(token)
        CommonStatusCodes.SUCCESS
    } catch (e: RuntimeException) {
        // AccountManager also rethrows failures from the system service as runtime exceptions.
        CommonStatusCodes.INTERNAL_ERROR
    }
}

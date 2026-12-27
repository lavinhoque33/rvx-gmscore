/*
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.auth.credentials.identity

import com.google.android.gms.common.api.CommonStatusCodes
import java.io.IOException

/** Local sign-out is still required when the server cannot confirm revocation. */
internal suspend fun <T> revokeGrants(
    grants: Iterable<T>,
    tokenFor: (T) -> String?,
    revoke: suspend (String) -> Int,
    clearLocal: (T) -> Unit
): Int {
    var status = CommonStatusCodes.SIGN_IN_REQUIRED
    for (grant in grants) {
        try {
            val token = tokenFor(grant)?.takeIf { it.isNotEmpty() } ?: continue
            if (revoke(token) != 200) {
                status = CommonStatusCodes.INTERNAL_ERROR
            } else if (status == CommonStatusCodes.SIGN_IN_REQUIRED) {
                status = CommonStatusCodes.SUCCESS
            }
        } catch (e: IOException) {
            status = CommonStatusCodes.NETWORK_ERROR
        } finally {
            clearLocal(grant)
        }
    }
    return status
}

internal inline fun clearCachedToken(token: String?, invalidate: (String) -> Unit): Int {
    if (token.isNullOrEmpty()) return CommonStatusCodes.DEVELOPER_ERROR
    return try {
        invalidate(token)
        CommonStatusCodes.SUCCESS
    } catch (e: RuntimeException) {
        // AccountManager also rethrows failures from the system service as runtime exceptions.
        CommonStatusCodes.INTERNAL_ERROR
    }
}

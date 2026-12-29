/*
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.auth.credentials.identity

import com.google.android.gms.common.api.CommonStatusCodes
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

class GrantRevocationTest {
    @Test
    fun rejectionIsNotMaskedByLaterSuccess() = runBlocking {
        val cleared = mutableListOf<String>()
        val status = revokeGrants(listOf("first", "second"), { it }, {
            if (it == "first") 400 else 200
        }, { cleared.add(it) })
        assertEquals(CommonStatusCodes.INTERNAL_ERROR, status)
        assertEquals(listOf("first", "second"), cleared)
    }

    @Test
    fun offlineDisconnectStillClearsAllLocalAccess() = runBlocking {
        val cleared = mutableListOf<Int>()
        val status = revokeGrants(listOf(1, 2), { if (it == 1) "test" else null }, {
            throw IOException()
        }, { cleared.add(it) })
        assertEquals(CommonStatusCodes.NETWORK_ERROR, status)
        assertEquals(listOf(1, 2), cleared)
    }

    @Test
    fun onlyConfirmedRemoteRevocationIsSuccess() = runBlocking {
        val absent = revokeGrants(listOf(1), { null }, { error("No grant to revoke") }, {})
        assertEquals(CommonStatusCodes.SIGN_IN_REQUIRED, absent)
        val accepted = revokeGrants(listOf(1), { "test" }, { 200 }, {})
        assertEquals(CommonStatusCodes.SUCCESS, accepted)
    }

    @Test
    fun clearingDistinguishesInvalidInputFromDeniedAccess() {
        assertEquals(CommonStatusCodes.DEVELOPER_ERROR, clearCachedToken("") { error("No token") })
        assertEquals(CommonStatusCodes.DEVELOPER_ERROR, clearCachedToken("  ") { error("No token") })
        assertEquals(CommonStatusCodes.INTERNAL_ERROR, clearCachedToken("test") { throw SecurityException() })
        var cleared: String? = null
        assertEquals(CommonStatusCodes.SUCCESS, clearCachedToken("test") { cleared = it })
        assertEquals("test", cleared)
    }
}

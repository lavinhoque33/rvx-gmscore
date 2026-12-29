/*
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.auth.credentials.identity

import com.google.android.gms.common.api.CommonStatusCodes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

class GrantRevocationTest {
    @Test
    fun rejectionIsNotMaskedByLaterSuccess() = runBlocking {
        val cleared = mutableListOf<String>()
        val status = revokeGrants(listOf("first", "second"), { listOf(it) }, {
            if (it == "first") 400 else 200
        }, { cleared.add(it) })
        assertEquals(CommonStatusCodes.INTERNAL_ERROR, status)
        assertEquals(listOf("first", "second"), cleared)
    }

    @Test
    fun offlineDisconnectStillClearsAllLocalAccess() = runBlocking {
        val cleared = mutableListOf<Int>()
        val status = revokeGrants(listOf(1, 2), { if (it == 1) listOf("test") else emptyList() }, {
            throw IOException()
        }, { cleared.add(it) })
        assertEquals(CommonStatusCodes.NETWORK_ERROR, status)
        assertEquals(listOf(1, 2), cleared)
    }

    @Test
    fun onlyConfirmedRemoteRevocationIsSuccess() = runBlocking {
        val cleared = mutableListOf<Int>()
        val absent = revokeGrants(listOf(1, 2), { if (it == 1) emptyList() else listOf(" ") }, {
            error("No grant to revoke")
        }, { cleared.add(it) })
        assertEquals(CommonStatusCodes.SIGN_IN_REQUIRED, absent)
        assertEquals(listOf(1, 2), cleared)
        val accepted = revokeGrants(listOf(1), { listOf("test") }, { 200 }, {})
        assertEquals(CommonStatusCodes.SUCCESS, accepted)
    }

    @Test
    fun snapshotsAllVariantsBeforeClearingAndRevokesEachOnce() = runBlocking {
        val cache = mutableMapOf(1 to listOf("a", "a", "b"), 2 to listOf("b", "c"))
        val sent = mutableListOf<String>()
        val status = revokeGrants(listOf(1, 2), { cache[it].orEmpty() }, {
            sent.add(it)
            if (it == "b") throw IOException()
            200
        }, { cache.clear() })
        assertEquals(listOf("a", "b", "c"), sent)
        assertEquals(CommonStatusCodes.NETWORK_ERROR, status)
    }

    @Test
    fun lookupFailureCannotPreventRemainingCleanupOrBecomeSuccess() = runBlocking {
        val cleared = mutableListOf<Int>()
        val status = revokeGrants(listOf(1, 2), {
            if (it == 1) throw SecurityException()
            listOf("available")
        }, { 200 }, { cleared.add(it) })
        assertEquals(CommonStatusCodes.INTERNAL_ERROR, status)
        assertEquals(listOf(1, 2), cleared)
    }

    @Test
    fun cancellationStopsRemoteCallsWithoutLeavingLaterLocalGrants() = runBlocking {
        val cleared = mutableListOf<Int>()
        val sent = mutableListOf<String>()
        try {
            revokeGrants(listOf(1, 2), { listOf(it.toString()) }, {
                sent.add(it)
                throw CancellationException()
            }, { cleared.add(it) })
            error("Cancellation was swallowed")
        } catch (_: CancellationException) {
            assertEquals(listOf("1"), sent)
            assertEquals(listOf(1, 2), cleared)
        }
    }

    @Test
    fun signOutIncludesUnrememberedClientButNotForeignAccount() {
        data class Option(val owner: Int?, val client: Int)
        val saved = listOf(Option(null, 1), Option(2, 2), Option(1, 3))
        val explicit = Option(1, 4)
        val options = signOutOptions(1, saved, explicit) { it.owner }
        assertEquals(listOf(saved[0], saved[2], explicit), options)
        assertEquals(listOf(explicit), signOutOptions(1, emptyList(), explicit) { it.owner })
        assertEquals(listOf(null), signOutOptions(1, emptyList<Option>(), null) { it.owner })
    }

    @Test
    fun verificationNeverFillsMissingScopesFromTheRequest() {
        val partial = verifiedScopes("  email  profile ")
        assertEquals(listOf("email", "profile"), partial)
        assertEquals(false, partial.containsAll(listOf("email", "profile", "openid")))
        for (missing in listOf(null, "", "  ")) {
            val result = runCatching { verifiedScopes(missing) }
            assertEquals(true, result.isFailure)
        }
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

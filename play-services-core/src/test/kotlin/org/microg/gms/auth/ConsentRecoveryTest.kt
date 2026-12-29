/*
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConsentRecoveryTest {
    private var now = 100L
    private val canceled = mutableListOf<Int>()
    private val queue = ReviewQueue<Int>({ now }) { canceled.add(it) }

    @Test
    fun expiryAppliesEvenAfterOpeningAndWithoutTimerDelivery() {
        queue.register("app", "first", 1)
        queue.register("other", "second", 2)
        now += 299_999L
        assertTrue(queue.open("first", false))
        now++
        assertFalse(queue.remove("first", approving = true))
        assertNull(queue.pending("other"))
        assertEquals(listOf(1, 2), canceled)
    }

    @Test
    fun registrationIsNotApprovalAndOnlyOneReviewCanFinish() {
        queue.register("app", "first", 1)
        assertFalse(queue.remove("first", approving = true))
        assertFalse(queue.open("first", restoring = true))
        assertTrue(queue.open("first", restoring = false))
        assertNull(queue.pending("app"))
        assertFalse(queue.open("first", restoring = false))
        assertTrue(queue.open("first", restoring = true))
        assertTrue(queue.remove("first", approving = true))
        assertFalse(queue.remove("first", approving = true))
        assertFalse(queue.open("first", restoring = true))
        assertEquals(listOf(1), canceled)
    }

    @Test
    fun replacementClientCompletionAndSignOutInvalidateOnlyTheMatchingReview() {
        queue.register("app", "old", 1)
        assertTrue(queue.open("old", false))
        queue.register("app", "new", 2)
        queue.register("other", "unrelated", 3)
        assertFalse(queue.remove("old", approving = true))
        assertFalse(queue.remove("old", approving = false))
        assertEquals(2, queue.pending("app"))
        assertTrue(queue.remove("new", approving = false))
        assertFalse(queue.open("new", false))
        queue.register("app", "latest", 4)
        assertTrue(queue.open("latest", false))
        queue.clear("app")
        assertFalse(queue.remove("latest", approving = true))
        assertEquals(3, queue.pending("other"))
        assertEquals(listOf(1, 2, 4), canceled)
    }

    @Test
    fun capacityEvictionInvalidatesOldHandlesAndKeepsReplacement() {
        repeat(32) { queue.register("app$it", "request$it", it) }
        queue.register("app0", "replacement", 32)
        queue.register("another", "new", 33)
        assertFalse(queue.open("request1", false))
        assertEquals(32, queue.pending("app0"))
        assertEquals(listOf(0, 1), canceled)
    }

    private fun binding(route: AuthRoute, type: Int = 0, delegatee: String? = null, target: String? = null,
                        certificate: ByteArray? = null, email: String? = null, profile: String? = null) =
        ConsentBinding(42, "real.app", "installed", route, type, delegatee, target, certificate,
            email = email, profile = profile)

    @Test
    fun explicitZeroAllowsOnlyAnAbsentTargetAndPreservesDelegatedRetryIdentity() {
        fun direct(type: Int, present: Boolean, value: String?) =
            ConsentBinding.direct(42, "real.app", "installed", type, present, value)

        assertNull(direct(0, false, null).delegatee)
        assertTrue(runCatching { direct(0, true, null) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { direct(3, false, null) }.exceptionOrNull() is IllegalArgumentException)
        val delegated = direct(3, true, "delegated.user")
        assertEquals(3, delegated.delegationType)
        assertEquals("delegated.user", delegated.delegatee)
        assertEquals("real.app", delegated.target)
    }

    @Test
    fun malformedDelegationCannotBeReconstructedAsOrdinaryApproval() {
        for ((type, id) in listOf(0 to "user", 1 to null, 1 to "", 1 to "  ", -1 to "user", 1 to "a\nb")) {
            val failure = runCatching { binding(AuthRoute.DIRECT, type, id) }.exceptionOrNull()
            assertTrue(failure is IllegalArgumentException)
        }
        for (route in listOf(AuthRoute.ACCOUNT_MANAGER, AuthRoute.SIGN_IN, AuthRoute.IDENTITY)) {
            assertTrue(runCatching { binding(route, 1, "user") }.exceptionOrNull() is IllegalArgumentException)
        }
        val direct = binding(AuthRoute.DIRECT, 1, "user")
        assertFalse(direct.legacy)
        assertFalse(direct.matches("real.app", 43, "installed"))
        assertFalse(direct.matches("real.app", 42, "replacement"))
        assertTrue(direct.matches("real.app", 42, "installed"))
    }

    @Test
    fun overrideIsNeverTheCallerAndCannotCrossRoutes() {
        val certificate = ByteArray(32)
        val override = binding(AuthRoute.ACCOUNT_MANAGER, target = "other.app", certificate = certificate)
        assertTrue(override.legacy)
        assertFalse(override.matches(override.target, 42, "installed"))
        assertTrue(override.matches("real.app", 42, "installed"))
        for ((route, target, bytes) in listOf(
            Triple(AuthRoute.ACCOUNT_MANAGER, "other.app", null),
            Triple(AuthRoute.ACCOUNT_MANAGER, null, certificate),
            Triple(AuthRoute.ACCOUNT_MANAGER, "other.app", ByteArray(1)),
            Triple(AuthRoute.DIRECT, "other.app", certificate),
            Triple(AuthRoute.IDENTITY, "other.app", certificate)
        )) {
            val failure = runCatching { binding(route, target = target, certificate = bytes) }.exceptionOrNull()
            assertTrue(failure is IllegalArgumentException)
        }
    }

    @Test
    fun modernReviewDisplaysRequestedClaimsWithoutExposingClientIdentifierAsScope() {
        val identity = binding(AuthRoute.IDENTITY, email = "1", profile = "0")
        assertTrue(identity.legacy)
        val idItems = identity.permissionItems("audience:server:client_id:client").toList()
        assertEquals(listOf("openid", "email"), idItems)
        val signIn = binding(AuthRoute.SIGN_IN, email = "1", profile = "1")
        val server = "oauth2:server:client_id:client:api_scope:email  read"
        assertEquals(listOf("email", "read", "profile"), signIn.permissionItems(server).toList())
    }
}

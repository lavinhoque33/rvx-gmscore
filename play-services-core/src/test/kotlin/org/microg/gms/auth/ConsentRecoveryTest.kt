/*
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConsentRecoveryTest {
    private var now = 100L
    private val canceled = mutableListOf<Int>()
    private val outcomes = mutableListOf<Pair<String, AuthEvent>>()
    private val queue = ReviewQueue<Int>({ now }, { canceled.add(it) }) { pkg, event -> outcomes.add(pkg to event) }
    private val read = ReviewKey("one", "read")
    private val write = ReviewKey("one", "write")
    private val other = ReviewKey("two", "read")

    @Test
    fun dashboardCountsOnlyDistinctUnexpiredReviewsAndShowsTheCorrectNextFamily() {
        val reviews = ReviewQueue<RequestFamily>({ now }, {}) { _, _ -> }
        reviews.register("app", read, "original", RequestFamily.OAUTH)
        reviews.register("app", read, "retry", RequestFamily.OAUTH)
        reviews.register("other", read, "unrelated", RequestFamily.WEB_LOGIN)
        now++
        reviews.register("app", write, "server", RequestFamily.SERVER_CODE)
        reviews.register("app", other, "account", RequestFamily.ID_TOKEN)
        val first = requireNotNull(reviews.pending("app"))
        assertEquals(3, first.count)
        assertEquals(read, first.key)
        assertEquals(RequestFamily.OAUTH, first.target)
        now += REVIEW_LIFETIME - 1
        val second = requireNotNull(reviews.pending("app"))
        assertEquals(2, second.count)
        assertEquals(RequestFamily.SERVER_CODE, second.target)
        assertTrue(reviews.open("server", false))
        assertNull(reviews.pending("app"))
        assertTrue(reviews.claim("server"))
        reviews.finish("server", null)
        val remaining = requireNotNull(reviews.pending("app"))
        assertEquals(1, remaining.count)
        assertEquals(other, remaining.key)
        assertEquals(RequestFamily.ID_TOKEN, remaining.target)
        reviews.clear("app", other.account)
        assertNull(reviews.pending("app"))
    }

    @Test
    fun retryDuringReviewAndApprovalCannotReplaceTheDisplayedPermission() {
        assertEquals("first", queue.register("app", read, "first", 1))
        assertEquals("first", queue.register("app", read, "before", 2))
        assertEquals(1, queue.pending("app")?.target)
        assertTrue(queue.open("first", false))
        now += 10_000L
        assertEquals("first", queue.register("app", read, "retry", 3))
        queue.handledByClient("first")
        queue.resolved("app", read)
        assertFalse(queue.open("retry", false))
        assertTrue(queue.claim("first"))
        queue.register("app", read, "during", 4)
        assertNull(queue.pending("app"))
        assertFalse(queue.claim("during"))
        queue.finish("first", null)
        assertNull(queue.pending("app"))
        assertFalse(queue.claim("first"))
        assertEquals(listOf(2, 3, 4, 1), canceled)
        assertTrue(outcomes.isEmpty())
    }

    @Test
    fun aDifferentGrantWaitsItsTurnAndCannotBeApprovedByThePreviousDialog() {
        queue.register("app", read, "first", 1)
        assertTrue(queue.open("first", false))
        queue.register("app", write, "second", 2)
        queue.register("app", other, "third", 3)
        queue.register("other", read, "independent", 4)
        assertEquals(4, queue.pending("other")?.target)
        assertNull(queue.pending("app"))
        assertFalse(queue.open("second", false))
        assertTrue(queue.claim("first"))
        assertFalse(queue.claim("second"))
        queue.finish("first", null)
        assertEquals(2, queue.pending("app")?.target)
        assertFalse(queue.claim("first"))
        assertFalse(queue.claim("second"))
        assertTrue(queue.open("second", false))
        queue.finish("second", AuthEvent.REVIEW_REJECTED)
        assertEquals(3, queue.pending("app")?.target)
        assertFalse(queue.claim("second"))
        assertEquals(listOf("app" to AuthEvent.REVIEW_REJECTED), outcomes)
    }

    @Test
    fun retryDoesNotExtendAnOpenReviewsDeadlineOrCancelANewerRequest() {
        queue.register("app", read, "original", 1)
        now += REVIEW_LIFETIME - 1
        assertTrue(queue.open("original", false))
        queue.register("app", read, "duplicate", 2)
        queue.register("app", write, "new", 3)
        now++
        assertFalse(queue.claim("original"))
        assertEquals(3, queue.pending("app")?.target)
        assertEquals(listOf("app" to AuthEvent.REVIEW_EXPIRED), outcomes)
        assertEquals(listOf(2, 1), canceled)
        now += REVIEW_LIFETIME
        assertNull(queue.pending("app"))
        assertEquals(listOf(2, 1, 3), canceled)
    }

    @Test
    fun restoringADialogNeverRestoresAnAlreadyConsumedDecision() {
        queue.register("app", read, "first", 1)
        assertFalse(queue.claim("first"))
        assertFalse(queue.open("first", true))
        assertTrue(queue.open("first", false))
        assertFalse(queue.open("first", false))
        assertTrue(queue.open("first", true))
        assertTrue(queue.claim("first"))
        queue.finish("first", AuthEvent.REVIEW_REJECTED)
        assertFalse(queue.claim("first"))
        assertFalse(queue.open("first", true))
        queue.finish("first", null)
        assertFalse(queue.open("first", false))
        assertEquals(listOf(1), canceled)
        assertTrue(outcomes.isEmpty())
    }

    @Test
    fun signOutWithdrawsOpenAndQueuedRequestsOnlyForTheAffectedAccountAndApp() {
        queue.register("app", read, "original", 1)
        assertTrue(queue.open("original", false))
        queue.register("app", write, "queued", 2)
        queue.register("app", other, "another", 3)
        queue.register("other", read, "unrelated", 4)
        queue.clear("app", read.account)
        assertFalse(queue.claim("original"))
        assertFalse(queue.open("queued", false))
        assertEquals(3, queue.pending("app")?.target)
        assertEquals(listOf(1, 2), canceled)
        assertEquals(List(2) { "app" to AuthEvent.REVIEW_REPLACED }, outcomes)
        queue.clear("app", null)
        assertNull(queue.pending("app"))
        assertEquals(4, queue.pending("other")?.target)
    }

    @Test
    fun clientCallbackAndSuccessfulSignInCannotDropUnrelatedReviews() {
        queue.register("app", read, "direct", 1)
        queue.register("app", write, "identity", 2)
        queue.register("app", other, "another", 3)
        queue.resolved("app", write)
        assertFalse(queue.open("identity", false))
        assertEquals(1, queue.pending("app")?.target)
        queue.handledByClient("direct")
        assertEquals(3, queue.pending("app")?.target)
        assertEquals(listOf(2, 1), canceled)
    }

    @Test
    fun failureDuringVerificationDoesNotReappearAsADenial() {
        queue.register("app", read, "missing", 1)
        queue.register("app", write, "next", 2)
        assertTrue(queue.open("missing", false))
        queue.finish("missing", AuthEvent.REVIEW_FAILED)
        queue.finish("missing", AuthEvent.REVIEW_REJECTED)
        assertFalse(queue.claim("missing"))
        assertEquals(2, queue.pending("app")?.target)
        assertEquals(listOf("app" to AuthEvent.REVIEW_FAILED), outcomes)
    }

    @Test
    fun capacityEvictsOnlyAnUnopenedRequest() {
        repeat(32) { queue.register("app$it", read, "request$it", it) }
        assertTrue(queue.open("request0", false))
        queue.register("another", read, "new", 33)
        assertFalse(queue.open("request1", false))
        assertTrue(queue.claim("request0"))
        assertEquals(33, queue.pending("another")?.target)
        assertEquals(listOf(1), canceled)
        assertEquals(listOf("app1" to AuthEvent.REVIEW_REPLACED), outcomes)
    }

    @Test
    fun fullCapacityNeverDisplacesInProgressDecisions() {
        repeat(32) {
            queue.register("app$it", read, "request$it", it)
            assertTrue(queue.open("request$it", false))
        }
        assertTrue(queue.claim("request0"))
        assertNull(queue.register("another", other, "new", 32))
        assertEquals(listOf(32), canceled)
        assertTrue(queue.claim("request1"))
        assertFalse(queue.claim("request0"))
        now += REVIEW_LIFETIME
        assertNull(queue.prune())
        assertEquals(2, outcomes.count { it.second == AuthEvent.REVIEW_FAILED })
        assertEquals(30, outcomes.count { it.second == AuthEvent.REVIEW_EXPIRED })
    }

    @Test
    fun equivalenceIncludesAccountSignerRouteTargetClientAndDelegation() {
        fun key(
            name: String = "first", type: String = "account", service: String = "oauth2:read write",
            uid: Int = 42, pkg: String = "real.app", signer: String = "installed", route: AuthRoute = AuthRoute.DIRECT,
            client: String? = null, email: String? = null, profile: String? = null, delegate: String? = null,
            delegation: Int = 0, target: String? = null, cert: ByteArray? = null
        ) = ConsentBinding(uid, pkg, signer, route, delegation, delegate, target, cert, client, email, profile)
            .reviewKey(name, type, service)

        val direct = key()
        assertEquals(direct, key(service = "oauth2:write  read read"))
        for (different in listOf(
            key(name = "second"), key(type = "work"), key(uid = 43), key(signer = "new"), key(pkg = "other.app"),
            key(route = AuthRoute.ACCOUNT_MANAGER), key(service = "oauth2:write"), key(service = "oauth2:Read write"),
            key(service = "oauth2:read write extra"), key(delegation = 1, delegate = "other")
        )) assertNotEquals(direct, different)
        assertNotEquals(key(delegation = 1, delegate = "a"), key(delegation = 2, delegate = "a"))
        assertNotEquals(key(delegation = 1, delegate = "a"), key(delegation = 1, delegate = "b"))
        val identity = key(route = AuthRoute.IDENTITY)
        assertNotEquals(identity, key(route = AuthRoute.SIGN_IN))
        assertNotEquals(identity, key(route = AuthRoute.IDENTITY, client = "server"))
        assertNotEquals(identity, key(route = AuthRoute.IDENTITY, email = "1"))
        assertNotEquals(identity, key(route = AuthRoute.IDENTITY, profile = "0"))
        fun override(target: String, cert: ByteArray) =
            key(route = AuthRoute.ACCOUNT_MANAGER, target = target, cert = cert)
        val original = override("another.app", ByteArray(32))
        assertEquals(original, override("another.app", ByteArray(32)))
        assertNotEquals(original, override("other.app", ByteArray(32)))
        assertNotEquals(original, override("another.app", ByteArray(32) { 1 }))
        val server = "oauth2:server:client_id:server:api_scope:"
        assertNotEquals(key(service = server + "read write"), key(service = server + "write read"))
        assertNotEquals(key(service = "audience:server:client_id:a"), key(service = "audience:server:client_id:b"))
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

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

class GrantIdentityTest {
    private fun grant(
        app: String = "lab.youtube", signer: String = "installed", target: String = app,
        effective: String = "wire", networkApp: String = "original.youtube", service: String = "oauth2:read write",
        client: String? = null, delegation: Int = 0, delegatee: String? = null,
        email: String? = null, profile: String? = null, legacy: String = "$app:$effective:$service",
        exact: Boolean = false
    ) = GrantIdentity(app, signer, target, effective, networkApp, service, client, delegation, delegatee,
        email, profile, legacy, exact)

    @Test fun laterSessionsReuseOnlyTheApprovedScopeSetAndNeverTheBearer() {
        val approved = grant()
        val silent = grant(service = "oauth2:write read read")
        val cached = mapOf(approved.tokenKey("session-one") to "first bearer")
        assertEquals(approved.permissionKey, silent.permissionKey)
        assertTrue(AccountPolicy.matches("lab.youtube", silent.permissionKey))
        assertNull(cached[silent.tokenKey("session-two")])
        assertNull(cached[silent.tokenKey(null)])
        assertTrue(silent.includesToken(approved.tokenKey("session-one")))
        assertFalse(silent.includesToken(grant(service = "oauth2:write").tokenKey("session-one")))
        assertFalse(silent.includesToken(grant(client = "another").tokenKey("session-one")))
        assertFalse(silent.includesToken(grant(app = "lab.music").tokenKey("session-two")))
        assertFalse(silent.tokenKey("session-two").contains("session-two"))
    }

    @Test fun renamedClientsAndSignerChangesDoNotInheritConsentOrCachedTokens() {
        val original = grant()
        for (other in listOf(
            grant(app = "lab.music"), grant(signer = "new signing key"), grant(target = "override.app"),
            grant(effective = "other wire identity"), grant(networkApp = "different.target"),
            grant(service = "oauth2:read write admin"), grant(service = "oauth2:Read write"),
            grant(client = "server"), grant(delegation = 1, delegatee = "user"), grant(profile = "1"),
            grant(email = "1"), grant(service = "oauth2:read write?include_email=1")
        )) {
            assertNotEquals(original.permissionKey, other.permissionKey)
            assertFalse(original.canRevokeRemotely(other.tokenKey(null)))
        }
        assertFalse(AccountPolicy.matches("lab.youtube.beta", original.permissionKey))
        assertFalse(AccountPolicy.matches("lab.music", original.permissionKey))
    }

    @Test fun nonceBoundTokensStayDistinctAndRevokeAsOneAudience() {
        val service = "audience:server:client_id:one"
        val id = grant(service = service, email = "0", profile = "1")
        val other = grant(service = service, email = "1", profile = "0")
        assertNotEquals(id.tokenKey("nonce-one"), id.tokenKey("nonce-two"))
        assertTrue(id.includesToken(id.tokenKey("nonce-one")))
        assertTrue(id.includesToken(id.tokenKey("nonce-two")))
        assertFalse(other.includesToken(id.tokenKey("nonce-one")))
        assertFalse(id.includesToken(grant(service = "audience:server:client_id:two").tokenKey("nonce-one")))
    }

    @Test fun oldRequestOptionsAreRecognizedForCleanupNotAsConsent() {
        val base = "lab.youtube:wire:oauth2:read write"
        val old = "$base?token_request_options=abc%2Bdef%3D"
        val renamed = grant()
        assertTrue(renamed.includesLegacy(old))
        assertNull(renamed.legacyKey(null))
        assertFalse(renamed.canRevokeRemotely(old))
        val plain = grant(exact = true)
        assertEquals(base, plain.legacyKey(null))
        assertNull(plain.legacyKey("new-session"))
        assertTrue(plain.canRevokeRemotely(old))
        assertFalse(plain.includesLegacy("$old&include_profile=1"))
        assertFalse(plain.includesLegacy("$old&token_request_options=again"))
        assertFalse(plain.includesLegacy("$base extra?token_request_options=abc"))
        assertFalse(plain.includesLegacy("$base?delegation_type=2&delegatee_user_id=user&token_request_options=s"))
        val id = grant(legacy = "$base?include_email=1&include_profile=0")
        assertTrue(id.includesLegacy("$old&include_email=1&include_profile=0"))
        assertFalse(id.includesLegacy("$old&include_email=0&include_profile=1"))
    }

    @Test fun delegatedRevocationRequiresBothTypeAndDelegateeEvenWithQueryCharacters() {
        val first = grant(delegation = 1, delegatee = "target&include_profile=1")
        val next = grant(delegation = 1, delegatee = "target", profile = "1")
        assertNotEquals(first.permissionKey, next.permissionKey)
        assertFalse(first.includesToken(next.tokenKey("same")))
        assertFalse(first.includesToken(grant(delegation = 2, delegatee = "target&include_profile=1").tokenKey(null)))
    }

    @Test fun ordinaryScopesRemainDistinctFromCustomServicesAndPrivateScopeLookalikes() {
        val approved = grant(service = "oauth2:read")
        val privateScope = "https://www.googleapis.com/auth/identity.plus.page.impersonation"
        for (service in listOf(
            "oauth2:$privateScope read", "oauth2:read $privateScope", "oauth2:prefix${privateScope} read",
            "oauth2:Read", "oauth2:read extra", "oauth2:email", "oauth2:https://www.googleapis.com/auth/userinfo.email"
        )) {
            val requested = grant(service = service)
            assertNotEquals(approved.permissionKey, requested.permissionKey)
            assertFalse(requested.coversRequestedScopes("read"))
            assertEquals(GrantRelation.DIFFERENT_SCOPES, requested.shape().difference(approved.shape()))
        }
        val short = grant(service = "oauth2:email")
        val url = grant(service = "oauth2:https://www.googleapis.com/auth/userinfo.email")
        assertNotEquals(short.permissionKey, url.permissionKey)
        assertFalse(url.coversRequestedScopes("email"))
    }

    @Test fun mixedRequestsHaveOnlyCoarsePublicDescriptions() {
        val services = mapOf(
            "oauth2:private.one private.two private.two" to RequestFamily.OAUTH,
            "audience:server:client_id:private.client" to RequestFamily.ID_TOKEN,
            "oauth2:server:client_id:private.client:api_scope:private.one private.two" to RequestFamily.SERVER_CODE,
            "weblogin:url=https://private.example" to RequestFamily.WEB_LOGIN,
            "oauth:private.service" to RequestFamily.LEGACY_OAUTH,
            "private.service" to RequestFamily.SERVICE
        )
        for ((service, family) in services) {
            val request = grant(service = service, delegation = 1, delegatee = "private.target")
            val info = request.shape().info
            assertEquals(family, info.family)
            assertEquals(if (family == RequestFamily.OAUTH) 2 else null, info.scopeCount)
            assertTrue(info.delegated)
            assertFalse(info.toString().contains("private"))
            assertFalse(info.toString().contains(request.permissionKey))
        }
        val many = grant(service = "oauth2:" + (1..120).joinToString(" "))
        assertEquals(100, many.shape().info.scopeCount)
        assertEquals(0, grant(service = "oauth2:").shape().info.scopeCount)
    }

    @Test fun identicalScopeCountsDoNotHideClientDelegationClaimOrSignerDifferences() {
        val approved = grant().shape()
        val variants = listOf(
            grant(service = "oauth2:read other") to GrantRelation.DIFFERENT_SCOPES,
            grant(signer = "replacement") to GrantRelation.DIFFERENT_CALLER,
            grant(target = "other") to GrantRelation.DIFFERENT_CALLER,
            grant(effective = "replacement") to GrantRelation.DIFFERENT_CALLER,
            grant(networkApp = "other") to GrantRelation.DIFFERENT_CALLER,
            grant(service = "oauth:read write") to GrantRelation.DIFFERENT_FAMILY,
            grant(client = "bound") to GrantRelation.DIFFERENT_CLIENT,
            grant(delegation = 1, delegatee = "target") to GrantRelation.DIFFERENT_DELEGATION,
            grant(profile = "0") to GrantRelation.DIFFERENT_CLAIMS,
            grant(email = "1") to GrantRelation.DIFFERENT_CLAIMS
        )
        for ((request, relation) in variants) {
            assertEquals(relation, request.shape().difference(approved))
            assertNotEquals(approved.key, request.permissionKey)
        }
        val id = "audience:server:client_id:"
        val code = "oauth2:server:client_id:"
        assertEquals(GrantRelation.DIFFERENT_CLIENT,
            grant(service = id + "a").shape().difference(grant(service = id + "b").shape()))
        assertEquals(GrantRelation.DIFFERENT_CLIENT, grant(service = code + "a:api_scope:one").shape()
            .difference(grant(service = code + "b:api_scope:one").shape()))
        assertEquals(GrantRelation.DIFFERENT_SERVICE, grant(service = code + "a:api_scope:one").shape()
            .difference(grant(service = code + "a:api_scope:two").shape()))
    }

    @Test fun explainOnlyActivePermissionsOnThisAccountNotTokenIndexesOrOverrideRecords() {
        val app = "lab.youtube"
        val approved = grant()
        val requested = grant(service = "oauth2:write").shape()
        val tokenIndex = "perm." + approved.tokenKey("session")
        val override = "override.$app:installed:other:other"
        val data = mutableMapOf(
            "rvx.count:$app" to "4", "rvx.entry:$app:0" to approved.permissionKey,
            "rvx.entry:$app:1" to tokenIndex, "rvx.entry:$app:2" to override,
            "rvx.entry:$app:3" to "grant.other.app:v2:key", "grant.other.app:v2:key" to "1",
            tokenIndex to "1", override to "1"
        )
        fun explain() = LocalAccess.compareGrant(app, requested, data::get)
        approved.shape()
        assertEquals(GrantRelation.NO_GRANT, explain())
        data[approved.permissionKey] = "1"
        assertEquals(GrantRelation.DIFFERENT_SCOPES, explain())
        assertEquals(GrantRelation.NO_GRANT, LocalAccess.compareGrant(app, requested) { null })
        val retry = grant(service = "oauth2:write read read").shape()
        assertEquals(GrantRelation.MATCHING, LocalAccess.compareGrant(app, retry, data::get))
        data[requested.key] = "0"
        assertEquals(GrantRelation.REVOKED, explain())
        data[requested.key] = "1"
        assertEquals(GrantRelation.MATCHING, explain())
        data.clear()
        assertEquals(GrantRelation.NO_GRANT, explain())
    }

    @Test fun unknownGrantDimensionsAndTruncatedIndexesNeverInventAnExplanation() {
        val app = "lab.youtube"
        val current = grant().shape()
        val old = grant(service = "oauth2:unobserved").permissionKey
        val data = mutableMapOf("rvx.count:$app" to "1", "rvx.entry:$app:0" to old, old to "1")
        fun explain() = LocalAccess.compareGrant(app, current, data::get)
        assertEquals(GrantRelation.OTHER_GRANT, explain())
        data["rvx.count:$app"] = "broken"
        assertEquals(GrantRelation.UNKNOWN, explain())
        data["rvx.count:$app"] = "65"
        assertEquals(GrantRelation.UNKNOWN, explain())
        data["rvx.count:$app"] = "64"
        assertEquals(GrantRelation.OTHER_GRANT, explain())
        data[old] = "0"
        assertEquals(GrantRelation.NO_GRANT, explain())
    }

    @Test fun partialOrMissingScopeEvidenceCannotPersistABroaderApproval() {
        val grant = grant()
        for (partial in listOf(null, "", "read", "read write.extra", "Write read")) {
            assertFalse(grant.coversRequestedScopes(partial))
        }
        assertTrue(grant.coversRequestedScopes("oauth2:write read extra"))
    }
}

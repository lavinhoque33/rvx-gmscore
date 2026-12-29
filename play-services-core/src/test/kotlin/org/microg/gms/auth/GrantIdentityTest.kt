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

    @Test fun partialOrMissingScopeEvidenceCannotPersistABroaderApproval() {
        val grant = grant()
        for (partial in listOf(null, "", "read", "read write.extra", "Write read")) {
            assertFalse(grant.coversRequestedScopes(partial))
        }
        assertTrue(grant.coversRequestedScopes("oauth2:write read extra"))
    }
}

/*
 * Copyright (C) 2026 lavin33
 * SPDX-License-Identifier: Apache-2.0
 * Written by lavin33, 2026-12-04
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class GrantedScopesTest {
    @Test
    fun bareAndPrefixedGrantsPreserveOrderAndCaseWithoutDuplicates() {
        val grants = "email https://example.org/Read"
        assertEquals(grants, GrantedScopes.normalize("  oauth2:email\t https://example.org/Read email\r\n"))
        assertEquals(grants, GrantedScopes.normalize("email  https://example.org/Read"))
    }

    @Test
    fun legacyOrMissingMetadataDoesNotInventGrants() {
        for (metadata in listOf(null, " ", "oauth2:\t")) {
            assertNull(GrantedScopes.encode("first", metadata))
        }
        assertNull(GrantedScopes.decode("first", null))
        assertNull(GrantedScopes.decode("first", "email profile"))
        assertNull(GrantedScopes.encode(null, "email"))
    }

    @Test
    fun replacementCannotInheritOldGrantsEvenForCollidingStringHashes() {
        val entry = requireNotNull(GrantedScopes.encode("token-Aa", "oauth2:email"))
        assertFalse(entry.contains("token-Aa"))
        assertEquals("email", GrantedScopes.decode("token-Aa", entry))
        assertNull(GrantedScopes.decode("token-BB", entry))
    }
}

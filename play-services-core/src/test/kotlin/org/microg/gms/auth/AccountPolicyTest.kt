/*
 * Copyright (C) 2026 lavin33
 * SPDX-License-Identifier: Apache-2.0
 * Written by lavin33, 2026-12-04
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.auth

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountPolicyTest {
    @Test
    fun revokeOnlyMatchesTheRequestingPackage() {
        val app = "app.music"
        assertTrue(AccountPolicy.matches(app, "perm.app.music:cert:oauth2:scope?include_profile=1"))
        assertTrue(AccountPolicy.matches(app, "override.app.music:cert:other.app:cert"))
        assertFalse(AccountPolicy.matches(app, "override.other.app:cert:app.music:cert"))
        assertFalse(AccountPolicy.matches(app, "perm.app.music.beta:cert:oauth2:scope"))
        assertFalse(AccountPolicy.matches(app, "perm.other.app:cert:oauth2:app.music:cert:scope"))
        assertFalse(AccountPolicy.matches(app, "perm.app.music:cert"))
        assertFalse(AccountPolicy.matches("app.music:cert", "perm.app.music:cert:other:service"))
        assertFalse(AccountPolicy.matches(app, "SID"))
    }

    @Test
    fun repairCannotAddAnotherAccountOrReplaceAKnownIdentity() {
        assertFalse(AccountPolicy.canRepair("expected", "other", "a", "a"))
        assertFalse(AccountPolicy.canRepair("expected", "expected", "a", "b"))
        assertFalse(AccountPolicy.canRepair("expected", "expected", "a", null))
        assertFalse(AccountPolicy.canRepair("", "", null, null))
        assertTrue(AccountPolicy.canRepair("expected", "expected", null, "a"))
        assertTrue(AccountPolicy.canRepair("expected", "expected", "a", "a"))
    }
}

/*
 * Copyright (C) 2026 lavin33
 * SPDX-License-Identifier: Apache-2.0
 * Written by lavin33, 2026-12-04
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.accountaction

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AccountHealthTest {
    @Test
    fun onlyAccountLevelFailuresAreRemembered() {
        assertEquals(AuthError.REAUTH, AccountHealth.issue("Error=BadAuthentication\nDetail=ignored"))
        assertEquals(AuthError.REAUTH, AccountHealth.issue("Error=NeedsBrowser\nUrl=https://example.org/"))
        assertEquals("AccountDisabled", AccountHealth.issue("Error=AccountDisabled"))
        assertNull(AccountHealth.issue("Error=NeedPermission"))
        assertNull(AccountHealth.issue("Error=NetworkError"))
        assertNull(AccountHealth.issue("Error=BadAuthentication\nError=AccountDeleted"))
        assertNull(AccountHealth.issue("Detail=AccountDisabled"))
    }
}

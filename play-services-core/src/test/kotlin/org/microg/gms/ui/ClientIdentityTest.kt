/*
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */
package org.microg.gms.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ClientIdentityTest {
    private val rvx = "app.rvx.android.gms"

    @Test fun providerChangeWinsOverOldRegistration() {
        val other = "app.revanced.android.gms"
        val result = ClientIdentity.identify(other, rvx, "com.google.android.youtube", true, rvx)
        assertEquals(ClientIdentity(other, ClientKind.YOUTUBE), result)
    }

    @Test fun identifiesUnregisteredMusicCloneAndRegisteredLegacyClient() {
        val music = ClientIdentity.identify(null, rvx, "com.google.android.apps.youtube.music", false, rvx)
        assertEquals(ClientIdentity(rvx, ClientKind.MUSIC), music)
        assertEquals(ClientIdentity(rvx, ClientKind.OTHER), ClientIdentity.identify(null, null, null, true, rvx))
    }

    @Test fun noStockOrMalformedProviderClaims() {
        assertNull(ClientIdentity.identify(null, null, "com.google.android.youtube", false, rvx))
        assertNull(ClientIdentity.identify("file:///bad", null, null, true, rvx))
        assertNull(ClientIdentity.identify(null, rvx, "unrelated", false, rvx))
    }
}

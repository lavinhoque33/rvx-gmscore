/*
 * Copyright (C) 2026 lavin33
 * SPDX-License-Identifier: Apache-2.0
 * Written by lavin33, 2026-12-04
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.gcm

import org.junit.Assert.assertEquals
import org.junit.Test

class GcmPrefsTest {
    private val initial = GcmPrefs(
        isGcmLogEnabled = false,
        lastPersistedId = null,
        confirmNewApps = false,
        gcmEnabled = true,
        networkMobile = 0,
        networkWifi = 0,
        networkRoaming = 0,
        networkOther = 0,
        learntMobileInterval = 0,
        learntWifiInterval = 0,
        learntOtherInterval = 0,
    )

    @Test
    fun reconnectRestoresSeparateIdsInArrivalOrder() {
        val ids = listOf("first:1", "second-2", "first:1")
        val stored = ids.fold(initial) { prefs, id ->
            prefs.copy(lastPersistedId = prefs.appendPersistentId(id))
        }

        assertEquals(ids, stored.lastPersistedIds)
    }

    @Test
    fun reconnectIgnoresEmptyEntriesWithoutChangingOpaqueIds() {
        val stored = initial.copy(lastPersistedId = "|one\\||two|")

        assertEquals(listOf("one\\", "two"), stored.lastPersistedIds)
    }

    @Test
    fun freshAndClearedSessionsSendNoIds() {
        assertEquals(emptyList<String>(), initial.lastPersistedIds)
        assertEquals(emptyList<String>(), initial.copy(lastPersistedId = "").lastPersistedIds)
    }
}

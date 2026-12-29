/*
 * SPDX-FileCopyrightText: 2026 lavin33
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.ui

import com.google.android.gms.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MessagingDiagnosticsTest {
    @Test
    fun disabledServicesTakePrecedenceOverNetworkErrors() {
        assertEquals(R.string.rvx_msg_checkin, reconnectBlock(false, true, false, false))
        assertEquals(R.string.rvx_msg_disabled, reconnectBlock(true, false, true, false))
    }

    @Test
    fun offlineAndDisabledNetworkRequireDifferentRemedies() {
        assertEquals(R.string.rvx_msg_offline, reconnectBlock(true, true, false, false))
        assertEquals(R.string.rvx_msg_offline, reconnectBlock(true, true, false, true))
        assertEquals(R.string.rvx_msg_network_disabled, reconnectBlock(true, true, true, false))
        assertNull(reconnectBlock(true, true, true, true))
    }
}

/*
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */
package org.microg.gms.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PortableSettingsTest {
    private val prefs = PortableSettings(true, false, true, 5, 0, -1, 30)
    private fun decode(text: String) = PortableSettings.read(text.byteInputStream(), setOf(-1, 0, 5, 30))

    @Test fun crossPlatformFilePreservesDisabledRoamingAndAutomaticWifi() {
        assertEquals(prefs, decode(prefs.encode().replace("\n", "\r\n") + "\r\n"))
    }

    @Test fun rejectsAmbiguousOrOutOfScopeBackupsBeforeApplyingAnything() {
        val text = prefs.encode()
        for (bad in listOf(
            text + "\naccount=private", text.replace("roaming=-1", "wifi=30"),
            text.replace("mobile=5", "mobile=999"), text.replace("true", "yes"),
            text.replace("v1", "v2"), text + "\n".repeat(1024), text.substringBeforeLast('\n')
        )) assertThrows(IllegalArgumentException::class.java) { decode(bad) }
    }
}

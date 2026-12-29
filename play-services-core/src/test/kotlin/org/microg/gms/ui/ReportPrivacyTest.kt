/*
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */
package org.microg.gms.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ReportPrivacyTest {
    @Test fun versionOnlyAllowsReleaseNumbers() {
        assertEquals("21.49.128", reportVersion("21.49.128"))
        for (value in listOf(null, "21.49.128\nprivate", "9.50-user@example.org", "12345678901234", "test")) {
            assertEquals("unknown", reportVersion(value))
        }
    }
}

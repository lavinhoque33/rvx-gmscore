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

class AuthErrorTest {
    @Test
    fun expiredCredentialsCanAppearAfterOtherFields() {
        for (body in listOf(
            " BadAuthentication\n",
            "Error=NeedsBrowser\nUrl=https://example.org/ignore\n",
            "Error=BadAuthentication\nInfo=extra",
            "Info=a=b\r\n Error = BadAuthentication \r\nUrl=https://example.org/\r\n"
        )) {
            assertEquals("NeedsBrowser", AuthError.fromBody(body).status)
        }
    }

    @Test
    fun outageAndConsentNeverTriggerSignIn() {
        assertEquals("ServiceUnavailable", AuthError.fromBody("Error 500").status)
        val outage = "Error=ServiceUnavailable\nInfo=BadAuthentication"
        assertEquals("ServiceUnavailable", AuthError.fromBody(outage).status)

        val consent = "Error=NeedPermission\r\nConsentDataBase64=YQ==\r\nInfo=Error 500"
        assertEquals("NeedPermission", AuthError.fromBody(consent).status)
        assertEquals("YQ==", AuthError.consentData(consent))
    }

    @Test
    fun ambiguousOrUntrustedFieldsDoNotBecomeRecoveryOrCallerData() {
        for (body in listOf(
            null, "", "Detail=Error=BadAuthentication", "Error=BadAuthentication\nError=NetworkError",
            "Error=BadAuthenticationSuffix", "Error=NeedsBrowserExtra", "Error=arbitrary details",
            "Url=NeedsBrowser", "Error=NeedsBrowser\nError=NeedPermission"
        )) {
            assertEquals("Unknown", AuthError.fromBody(body).status)
        }
        assertNull(AuthError.consentData("ConsentDataBase64=a\nConsentDataBase64=b"))
    }

    @Test
    fun structuredDeviceRequirementsRemainDistinct() {
        assertEquals("DeviceManagementRequired", authErrorCode("Info=x\nError=DeviceManagementRequired\n"))
    }
}

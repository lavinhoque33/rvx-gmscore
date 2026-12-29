/*
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */
package org.microg.gms.gcm

import org.junit.Assert.assertEquals
import org.junit.Test
import org.microg.gms.common.HttpFormClient.RequestContentDynamic

class RegistrationFieldsTest {
    // Inspect the form fields consumed by HttpFormClient without sending a request.
    private fun fields(request: RegisterRequest): Map<*, *> {
        val dynamic = request.javaClass.declaredFields.single {
            it.isAnnotationPresent(RequestContentDynamic::class.java)
        }
        dynamic.isAccessible = true
        return dynamic.get(request) as Map<*, *>
    }

    @Test fun companionSendsBothSubscriptionFieldsWithoutDoublePrefixing() {
        for (scope in listOf("GCM", "DeviceKeyRequest")) {
            val request = RegisterRequest().sender("example").extraParam("scope", scope)
            request.internalSubscription()
            assertEquals(mapOf(
                "subscription" to "example", "X-subscription" to "example",
                "subtype" to "example", "X-subtype" to "example", "X-scope" to scope
            ), fields(request))
        }
    }

    @Test fun clientExtrasCannotOverwriteTopLevelFields() {
        val request = RegisterRequest().sender("client").extraParam("subscription", "topic")
            .extraParam("scope", "client-scope")
            .extraParam("app", "other").extraParam("sender", "other").extraParam("delete", "true")
        assertEquals(mapOf("X-subscription" to "topic", "X-app" to "other", "X-sender" to "other",
            "X-delete" to "true", "X-scope" to "client-scope"), fields(request))
    }
}

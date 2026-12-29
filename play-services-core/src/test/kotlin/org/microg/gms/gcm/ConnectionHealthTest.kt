/*
 * Modified by lavin33, 2026-12-04
 */
package org.microg.gms.gcm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConnectionHealthTest {
    @Test
    fun malformedCategoriesCannotBecomePerAppKeys() {
        for (value in listOf(null, "", "a.", ".a", "a..b", "app.42", "x/y", "x:y", "x@y", "a b", "a\u0000b")) {
            assertNull(healthPackage(value))
        }
        assertNull(healthPackage("p".repeat(256)))
        assertEquals("org.app_2.client", healthPackage("org.app_2.client"))
        assertEquals("p".repeat(255), healthPackage("p".repeat(255)))
    }

    @Test
    fun unsupportedEventsFromAnotherVersionNeverResolveToAnUnrelatedResource() {
        assertNull(TransportEvent.decode(null))
        assertNull(TransportEvent.decode("123456"))
        assertNull(TransportEvent.decode("REGISTER_FAILED: private data"))
        assertEquals(TransportEvent.DISPATCHED, TransportEvent.decode("DISPATCHED"))
    }
}

/*
 * Copyright (C) 2026 lavin33
 * SPDX-License-Identifier: Apache-2.0
 * Written by lavin33, 2026-12-04
 * Modified by lavin33, 2026-12-04
 */
package org.microg.gms.checkin

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class CheckinStateTest {
    private val fresh = LastCheckinInfo(100, 1, 2, "", "", "")
    private val stale = fresh.copy(lastCheckin = 1)
    private val incomplete = fresh.copy(securityToken = 0)

    @Test
    fun concurrentWaitersReadPersistedIdentityAndIgnoreOldReceiver() = runBlocking {
        val state = CheckinState(10_000)
        var stored = incomplete
        val receivers = mutableListOf<() -> Unit>()
        fun request() = async(start = CoroutineStart.UNDISPATCHED) {
            state.ensure(50, { stored }, { true }) { receivers.add(it) }
        }

        val first = request()
        val second = request()
        assertEquals(1, receivers.size)
        stored = fresh
        receivers.single()()
        assertEquals(fresh, first.await())
        assertEquals(fresh, second.await())

        stored = stale
        val third = request()
        receivers.first()()
        kotlinx.coroutines.yield()
        assertFalse(third.isCompleted)
        stored = fresh.copy(androidId = 3)
        receivers.last()()
        assertEquals(stored, third.await())
    }

    @Test
    fun concurrentRefreshBeforeStartSkipsService() = runBlocking {
        var reads = 0
        val result = CheckinState(1000).ensure(50, { if (++reads == 1) incomplete else fresh }, { true }) {
            throw AssertionError("Redundant checkin")
        }
        assertEquals(fresh, result)
    }

    @Test
    fun rejectedStartAndTimeoutUseOnlyCompleteIdentity() {
        runBlocking {
            val state = CheckinState(0)
            assertEquals(stale, state.ensure(50, { stale }, { true }) { throw SecurityException() })
            assertEquals(stale, state.ensure(50, { stale }, { true }) { })
        }
        assertThrows(IllegalStateException::class.java) {
            runBlocking { CheckinState(0).ensure(50, { incomplete }, { true }) { } }
        }
    }

    @Test
    fun clearingOrDisablingDuringRefreshRejectsFallback() {
        for (disable in listOf(true, false)) {
            var stored = stale
            var enabled = true
            assertThrows(IllegalStateException::class.java) {
                runBlocking {
                    CheckinState(1000).ensure(50, { stored }, { enabled }) { done ->
                        if (disable) enabled = false else stored = incomplete
                        done()
                    }
                }
            }
        }
    }
}

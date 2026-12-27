/*
 * Copyright (C) 2026 lavin33
 * SPDX-License-Identifier: Apache-2.0
 * Written by lavin33, 2026-12-04
 * Modified by lavin33, 2026-12-04
 */
package org.microg.gms.checkin

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference

internal class CheckinState(private val timeoutMillis: Long) {
    private val pending = AtomicReference<CompletableDeferred<Unit>>()

    companion object {
        @JvmStatic
        fun isUsable(info: LastCheckinInfo): Boolean =
            info.androidId != 0L && info.securityToken != 0L && info.lastCheckin > 0
    }

    suspend fun ensure(
        freshSince: Long,
        read: () -> LastCheckinInfo,
        enabled: () -> Boolean,
        start: (done: () -> Unit) -> Unit
    ): LastCheckinInfo {
        check(enabled()) { "Checkin disabled" }
        val initial = read()
        if (isUsable(initial) && initial.lastCheckin >= freshSince) return initial

        val signal = acquire(freshSince, read, enabled, start)
        // A timeout releases all waiters. A late receiver can only complete its own generation.
        if (withTimeoutOrNull(timeoutMillis) { signal.await() } == null) signal.complete(Unit)

        val current = read()
        check(enabled() && isUsable(current)) { "No checkin available" }
        return current
    }

    private fun acquire(
        freshSince: Long,
        read: () -> LastCheckinInfo,
        enabled: () -> Boolean,
        start: (done: () -> Unit) -> Unit
    ): CompletableDeferred<Unit> {
        while (true) {
            pending.get()?.let { return it }
            val signal = CompletableDeferred<Unit>()
            if (!pending.compareAndSet(null, signal)) continue
            signal.invokeOnCompletion { pending.compareAndSet(signal, null) }

            try {
                val current = read()
                if (!enabled() || (isUsable(current) && current.lastCheckin >= freshSince)) {
                    signal.complete(Unit)
                } else {
                    start { signal.complete(Unit) }
                }
            } catch (_: RuntimeException) {
                // A denied service start must not prevent use of an existing enabled identity.
                signal.complete(Unit)
            }
            return signal
        }
    }
}

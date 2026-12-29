/*
 * Modified by lavin33, 2026-12-04
 */
package org.microg.gms.gcm;

/** Elapsed time only. Broadcast bursts must neither bypass nor postpone an outstanding retry. */
final class RecoveryGate {
    static final long RESPONSE_TIMEOUT = 90_000L;
    private long delay;
    private long due;
    private long manualAfter;

    synchronized long retryAt(long now) {
        if (due > now) return due;
        due = now + (delay == 0 ? 5_000 : delay);
        if (delay < 60_000) delay += 10_000;
        if (delay >= 60_000 && delay < 600_000) delay += 60_000;
        return due;
    }

    synchronized boolean waiting(long now) {
        return now < due;
    }

    synchronized boolean acceptManual(long now) {
        if (waiting(now) || now < manualAfter) return false;
        manualAfter = now + 10_000;
        return true;
    }

    synchronized void recovered() {
        delay = due = 0;
    }

    static boolean expired(long deadline, long now) {
        return deadline != 0 && now >= deadline;
    }
}

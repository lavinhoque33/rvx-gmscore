/*
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */
package org.microg.gms.auth

/** Both fields are local, length-delimited fingerprints. Never expose them in history or reports. */
internal data class ReviewKey(val account: String, val request: String)

internal class QueueHead<T>(val target: T, val key: ReviewKey, val count: Int)

internal const val REVIEW_LIFETIME = 5 * 60_000L
private const val CAPACITY = 32

/** Only the dashboard capabilities live here. Client callbacks stay with their original immutable intents. */
internal class ReviewQueue<T : Any>(
    private val clock: () -> Long,
    private val cancel: (T) -> Unit,
    private val record: (String, AuthEvent) -> Unit
) {
    private enum class State { WAITING, OPEN, APPROVING }
    private class Entry<T>(val pkg: String, val key: ReviewKey, val id: String, val target: T, var since: Long) {
        var state = State.WAITING
    }

    private val entries = linkedMapOf<String, Entry<T>>()

    private fun retire(entry: Entry<T>, reason: AuthEvent? = null) {
        cancel(entry.target)
        if (reason != null) record(entry.pkg, reason)
    }

    @Synchronized
    fun register(pkg: String, key: ReviewKey, id: String, target: T): String? {
        prune()
        // A retry must neither replace the displayed capability nor extend its deadline.
        val same = entries.values.firstOrNull { it.pkg == pkg && it.key == key }
        if (same != null) {
            cancel(target)
            return same.id
        }
        if (entries.size == CAPACITY) {
            val oldest = entries.values.firstOrNull { it.state == State.WAITING }
            if (oldest == null) {
                cancel(target)
                record(pkg, AuthEvent.REVIEW_REPLACED)
                return null
            }
            entries.remove(oldest.id)
            retire(oldest, AuthEvent.REVIEW_REPLACED)
        }
        entries[id] = Entry(pkg, key, id, target, clock())
        return id
    }

    @Synchronized
    fun prune(): Long? {
        val now = clock()
        var next = REVIEW_LIFETIME
        val iterator = entries.values.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val age = now - entry.since
            if (age !in 0 until REVIEW_LIFETIME) {
                iterator.remove()
                // An accepted choice cannot be replayed. Forget abandoned work if the UI process died.
                val reason = if (entry.state == State.APPROVING) AuthEvent.REVIEW_FAILED else AuthEvent.REVIEW_EXPIRED
                retire(entry, reason)
            } else next = minOf(next, REVIEW_LIFETIME - age)
        }
        return if (entries.isEmpty()) null else next
    }

    @Synchronized
    fun pending(pkg: String): QueueHead<T>? {
        prune()
        val head = entries.values.firstOrNull { it.pkg == pkg } ?: return null
        if (head.state != State.WAITING) return null
        return QueueHead(head.target, head.key, entries.values.count { it.pkg == pkg })
    }

    @Synchronized
    fun open(id: String, restoring: Boolean): Boolean {
        prune()
        val entry = entries[id] ?: return false
        if (restoring) return entry.state == State.OPEN
        if (entry.state != State.WAITING || entries.values.first { it.pkg == entry.pkg } !== entry) return false
        entry.state = State.OPEN
        return true
    }

    @Synchronized
    fun claim(id: String): Boolean {
        prune()
        val entry = entries[id] ?: return false
        if (entry.state != State.OPEN) return false
        // Keep the fingerprint pinned while the network call runs, not just until the button is pressed.
        entry.state = State.APPROVING
        entry.since = clock()
        return true
    }

    @Synchronized
    fun finish(id: String, reason: AuthEvent?) {
        prune()
        val entry = entries[id] ?: return
        if (entry.state != (if (reason == null) State.APPROVING else State.OPEN)) return
        entries.remove(id)
        retire(entry, reason)
    }

    /** A client handling its own recovery must not dismiss an already displayed dashboard request. */
    @Synchronized
    fun handledByClient(id: String) {
        prune()
        val entry = entries[id] ?: return
        if (entry.state != State.WAITING) return
        entries.remove(id)
        retire(entry)
    }

    @Synchronized
    fun resolved(pkg: String, key: ReviewKey) {
        val entry = entries.values.firstOrNull { it.pkg == pkg && it.key == key } ?: return
        handledByClient(entry.id)
    }

    @Synchronized
    fun clear(pkg: String, account: String?) {
        val iterator = entries.values.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.pkg != pkg || (account != null && entry.key.account != account)) continue
            iterator.remove()
            retire(entry, AuthEvent.REVIEW_REPLACED)
        }
    }
}

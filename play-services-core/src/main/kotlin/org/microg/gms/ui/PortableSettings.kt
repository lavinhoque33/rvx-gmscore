/*
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */
package org.microg.gms.ui

import java.io.InputStream

/** Deliberately excludes account settings, app grants, device state, identities and learned network state. */
internal data class PortableSettings(
    val automatic: Boolean,
    val preview: Boolean,
    val confirmNewApps: Boolean,
    val mobile: Int,
    val wifi: Int,
    val roaming: Int,
    val other: Int
) {
    fun encode(): String = """
        $HEADER
        automatic=$automatic
        preview=$preview
        confirmNewApps=$confirmNewApps
        mobile=$mobile
        wifi=$wifi
        roaming=$roaming
        other=$other
    """.trimIndent()

    companion object {
        private const val HEADER = "RVX GmsCore settings v1"
        private const val LIMIT = 1024

        fun read(input: InputStream, intervals: Set<Int>): PortableSettings {
            val bytes = ByteArray(LIMIT + 1)
            var length = 0
            while (length <= LIMIT) {
                val count = input.read(bytes, length, bytes.size - length)
                if (count == -1) break
                require(count > 0)
                length += count
            }
            require(length <= LIMIT)
            val lines = String(bytes, 0, length, Charsets.UTF_8).trimEnd('\n', '\r').lines()
            require(lines.size == 8 && lines.first() == HEADER)
            val fields = lines.drop(1).associate { it.substringBefore('=') to it.substringAfter('=', "") }
            fun value(key: String) = requireNotNull(fields[key])
            fun interval(key: String) = value(key).toInt().also { require(it in intervals) }
            return PortableSettings(
                value("automatic").toBooleanStrict(), value("preview").toBooleanStrict(),
                value("confirmNewApps").toBooleanStrict(), interval("mobile"), interval("wifi"),
                interval("roaming"), interval("other")
            )
        }
    }
}

/*
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */
package org.microg.gms.ui

internal enum class ClientKind { YOUTUBE, MUSIC, OTHER }

internal data class ClientIdentity(val provider: String, val kind: ClientKind) {
    companion object {
        const val BROKER_KEY = "app.revanced.MICROG_PACKAGE_NAME"
        const val IDENTITY_SUFFIX = ".SPOOFED_PACKAGE_NAME"
        private val brokerName = Regex("[a-zA-Z][a-zA-Z0-9_.]*\\.android\\.gms")

        // Client metadata describes routing only. Never use it to authorize a caller.
        fun identify(
            selected: String?,
            declared: String?,
            original: String?,
            registered: Boolean,
            companion: String
        ): ClientIdentity? {
            val provider = selected ?: declared ?: if (registered) companion else return null
            if (!brokerName.matches(provider)) return null
            val kind = when (original) {
                "com.google.android.youtube" -> ClientKind.YOUTUBE
                "com.google.android.apps.youtube.music" -> ClientKind.MUSIC
                else -> ClientKind.OTHER
            }
            if (selected == null && !registered && kind == ClientKind.OTHER) return null
            return ClientIdentity(provider, kind)
        }
    }
}

/*
 * Copyright (C) 2026 lavin33
 * SPDX-License-Identifier: Apache-2.0
 * Written by lavin33, 2026-12-04
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.auth

internal object AccountPolicy {
    private val packagePattern = Regex("[a-zA-Z][a-zA-Z0-9_]*(?:[.][a-zA-Z][a-zA-Z0-9_]*)*")

    fun validPackage(name: String) = packagePattern.matches(name)

    fun matches(name: String, key: String): Boolean {
        if (!validPackage(name)) return false
        val prefix = when {
            key.startsWith("perm.") -> "perm.$name:"
            key.startsWith("grant.") -> "grant.$name:"
            key.startsWith("override.") -> "override.$name:"
            else -> return false
        }
        if (!key.startsWith(prefix)) return false
        return key.indexOf(':', prefix.length) > prefix.length
    }

    fun canRepair(expected: String, actual: String?, storedId: String?, returnedId: String?): Boolean =
        expected.isNotBlank() && expected == actual && (storedId.isNullOrEmpty() || storedId == returnedId)
}

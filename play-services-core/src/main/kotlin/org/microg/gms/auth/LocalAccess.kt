/*
 * Copyright (C) 2026 lavin33
 * SPDX-License-Identifier: Apache-2.0
 * Written by lavin33, 2026-12-04
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.auth

import android.accounts.Account
import android.accounts.AccountManager
import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.microg.gms.common.Constants
import java.io.File
import java.io.RandomAccessFile

internal data class Access(
    val account: Account,
    val app: String,
    val grants: Int,
    val cached: Boolean,
    val visible: Boolean
)

/** Android provides no enumeration of authenticator data. Keep keys, never token values, with the account. */
object LocalAccess {
    private const val APPS = "rvx.apps"
    private const val COUNT = "rvx.count:"
    private const val ENTRY = "rvx.entry:"
    private const val INDEXED = "rvx.indexed:"
    private const val RESET = "rvx.reset."

    private fun AccountManager.apps(account: Account): Set<String> {
        val data = getUserData(account, APPS) ?: return emptySet()
        val array = JSONArray(data)
        return (0 until array.length()).mapTo(linkedSetOf()) { array.getString(it) }
    }

    // Auth services and the settings activity can run in different processes.
    @Synchronized
    private fun <T> locked(context: Context, action: () -> T): T {
        RandomAccessFile(File(context.filesDir, "account-access.lock"), "rw").use { file ->
            val lock = file.channel.lock()
            try {
                return action()
            } finally {
                lock.release()
            }
        }
    }

    // Keep variable-length service keys separate: an app's combined scopes may exceed a Binder transaction.
    private fun AccountManager.count(account: Account, app: String) =
        getUserData(account, COUNT + app)?.toInt() ?: 0

    private fun AccountManager.keys(account: Account, app: String) = sequence {
        for (index in 0 until count(account, app)) {
            val key = getUserData(account, "$ENTRY$app:$index") ?: continue
            if (AccountPolicy.matches(app, key)) yield(key)
        }
    }

    private fun AccountManager.clear(account: Account, key: String) {
        setUserData(account, key, null)
        if (!key.startsWith("perm.")) return
        val tokenKey = key.removePrefix("perm.")
        setAuthToken(account, tokenKey, null)
        setUserData(account, "EXP.$tokenKey", null)
        setUserData(account, "GRANTS.$tokenKey", null)
    }

    // Learn old grants on first use. After a reset, discard unindexed pre-upgrade entries before any reuse.
    @JvmStatic
    fun track(context: Context, account: Account, app: String?, key: String) {
        if (app == null || account.type != AuthConstants.DEFAULT_ACCOUNT_TYPE) return
        if (app == context.packageName || app == Constants.GMS_PACKAGE_NAME || !AccountPolicy.matches(app, key)) return
        val manager = AccountManager.get(context)
        if (manager.getUserData(account, INDEXED + key) == "1") return
        locked(context) {
            if (manager.getUserData(account, INDEXED + key) == "1") return@locked
            if (manager.getUserData(account, RESET + app) == "1") manager.clear(account, key)

            val apps = manager.apps(account)
            if (app !in apps) manager.setUserData(account, APPS, JSONArray(apps + app).toString())
            val index = manager.count(account, app)
            manager.setUserData(account, "$ENTRY$app:$index", key)
            manager.setUserData(account, COUNT + app, (index + 1).toString())
            manager.setUserData(account, INDEXED + key, "1")
        }
    }

    internal fun list(context: Context, selected: Account?, filter: String?): List<Access> {
        val manager = AccountManager.get(context)
        val accounts = manager.getAccountsByType(AuthConstants.DEFAULT_ACCOUNT_TYPE)
        val result = mutableListOf<Access>()
        for (account in accounts) {
            if (selected != null && selected != account) continue
            val visibility = if (Build.VERSION.SDK_INT >= 26) {
                manager.getPackagesAndVisibilityForAccount(account).orEmpty()
            } else emptyMap()
            val apps = if (filter != null) setOf(filter) else manager.apps(account) + visibility.keys
            for (app in apps) {
                if (app == context.packageName || app == Constants.GMS_PACKAGE_NAME) continue
                if (!AccountPolicy.validPackage(app)) continue
                val visible = visibility[app] == AccountManager.VISIBILITY_VISIBLE ||
                    visibility[app] == AccountManager.VISIBILITY_USER_MANAGED_VISIBLE
                var grants = 0
                var cached = false
                for (key in manager.keys(account, app)) {
                    if (manager.getUserData(account, key) == "1") grants++
                    if (!cached && key.startsWith("perm.")) {
                        cached = manager.peekAuthToken(account, key.removePrefix("perm.")) != null
                    }
                }
                if (visible || grants > 0 || cached) result.add(Access(account, app, grants, cached, visible))
            }
        }
        return result.sortedBy { it.app }
    }

    internal fun revoke(context: Context, access: Access): Boolean = locked(context) {
        val (account, app) = access
        val manager = AccountManager.get(context)
        val current = list(context, account, app).singleOrNull() ?: return@locked false
        manager.setUserData(account, RESET + app, "1")
        for (key in manager.keys(account, app)) manager.clear(account, key)
        if (current.cached) AuthDiagnostics.record(context, app, AuthEvent.INVALIDATED)
        if (Build.VERSION.SDK_INT >= 26 && current.visible) {
            manager.setAccountVisibility(account, app, AccountManager.VISIBILITY_USER_MANAGED_NOT_VISIBLE)
        }
        list(context, account, app).isEmpty()
    }
}

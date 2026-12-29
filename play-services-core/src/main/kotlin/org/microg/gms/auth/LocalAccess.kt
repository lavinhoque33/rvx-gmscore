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
internal object LocalAccess {
    private const val APPS = "rvx.apps"
    private const val COUNT = "rvx.count:"
    private const val ENTRY = "rvx.entry:"
    private const val INDEXED = "rvx.indexed:"
    private const val RESET = "rvx.reset."
    private const val REVISION = "rvx.revision:"
    private val monitor = Any()

    private fun AccountManager.apps(account: Account): Set<String> {
        val data = getUserData(account, APPS) ?: return emptySet()
        val array = JSONArray(data)
        return (0 until array.length()).mapTo(linkedSetOf()) { array.getString(it) }
    }

    // Auth services and the settings activity can run in different processes.
    private fun <T> locked(context: Context, action: () -> T): T {
        // Committing a response also indexes its token keys. Do not take a second overlapping file lock.
        if (Thread.holdsLock(monitor)) return action()
        synchronized(monitor) {
            RandomAccessFile(File(context.filesDir, "account-access.lock"), "rw").use { file ->
                val lock = file.channel.lock()
                try {
                    return action()
                } finally {
                    lock.release()
                }
            }
        }
    }

    @JvmStatic
    fun revision(context: Context, account: Account, app: String): String? =
        AccountManager.get(context).getUserData(account, REVISION + app)

    // Mark only actual approval attempts. A package reset must invalidate even a first, not-yet-indexed grant.
    @JvmStatic
    fun approvalRevision(context: Context, account: Account, app: String): String = locked(context) {
        revision(context, account, app) ?: "0".also {
            AccountManager.get(context).setUserData(account, REVISION + app, it)
        }
    }

    private fun AccountManager.advance(account: Account, app: String) {
        val key = REVISION + app
        setUserData(account, key, ((getUserData(account, key)?.toLong() ?: 0L) + 1L).toString())
    }

    /** A revoke while the network request was in flight wins. Never hold the file lock across the request. */
    @JvmStatic
    fun commit(context: Context, account: Account, app: String, before: String?, store: Runnable): Boolean =
        locked(context) {
            if (revision(context, account, app) != before) return@locked false
            store.run()
            true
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

    // Read-only: no indexing, visibility changes or permission writes while explaining a decision. Limit
    // AccountManager calls on denial even if an app has generated thousands of nonce-specific token keys.
    @JvmStatic
    fun relation(context: Context, account: Account, app: String, shape: GrantShape): GrantRelation {
        if (account.type != AuthConstants.DEFAULT_ACCOUNT_TYPE) return GrantRelation.UNKNOWN
        val manager = AccountManager.get(context)
        return try {
            compareGrant(app, shape) { manager.getUserData(account, it) }
        } catch (_: SecurityException) {
            GrantRelation.UNKNOWN
        } catch (_: IllegalArgumentException) {
            GrantRelation.UNKNOWN
        }
    }

    internal inline fun compareGrant(app: String, shape: GrantShape, read: (String) -> String?): GrantRelation {
        if (!AccountPolicy.matches(app, shape.key)) return GrantRelation.UNKNOWN
        when (read(shape.key)) {
            "1" -> return GrantRelation.MATCHING
            "0" -> return GrantRelation.REVOKED
        }
        val size = read(COUNT + app)?.let { it.toIntOrNull() ?: return GrantRelation.UNKNOWN } ?: 0
        if (size < 0) return GrantRelation.UNKNOWN
        var fallback = if (size > 64) GrantRelation.UNKNOWN else GrantRelation.NO_GRANT
        for (index in size - 1 downTo maxOf(0, size - 64)) {
            val key = read("$ENTRY$app:$index") ?: continue
            if (!AccountPolicy.matches(app, key) || key.startsWith("override.") ||
                key.startsWith("perm.$app:v2:") || read(key) != "1") continue
            val previous = RecentRequests.find(key)
            if (previous != null) return shape.difference(previous)
            fallback = GrantRelation.OTHER_GRANT
        }
        return fallback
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

    @JvmStatic
    fun tokens(context: Context, account: Account, app: String, identity: GrantIdentity): List<String> =
        locked(context) {
            val manager = AccountManager.get(context)
            val tokens = linkedSetOf<String>()
            for (key in manager.keys(account, app)) {
                if (!key.startsWith("perm.")) continue
                val tokenKey = key.removePrefix("perm.")
                if (!identity.canRevokeRemotely(tokenKey)) continue
                manager.peekAuthToken(account, tokenKey)?.takeIf { it.isNotBlank() }?.let(tokens::add)
            }
            tokens.toList()
        }

    /** Remove every known nonce/session token and its evidence, but only for this grant family. */
    @JvmStatic
    fun revokeGrant(context: Context, account: Account, app: String, identity: GrantIdentity) = locked(context) {
        val manager = AccountManager.get(context)
        manager.advance(account, app)
        // Tombstone the v2 grant so unindexed, pre-upgrade permissions cannot subsequently restore it.
        manager.setUserData(account, identity.permissionKey, "0")
        manager.clear(account, identity.legacyPermission)
        manager.clear(account, "perm." + identity.tokenKey(null))
        for (key in manager.keys(account, app)) {
            if (!key.startsWith("perm.")) continue
            val tokenKey = key.removePrefix("perm.")
            if (identity.includesToken(tokenKey) || identity.includesLegacy(tokenKey)) manager.clear(account, key)
        }
    }

    // Uninstalled packages have no certificate to reconstruct a manager with. Never guess a signer.
    fun clearPackage(context: Context, app: String) {
        if (!AccountPolicy.validPackage(app) || app == context.packageName || app == Constants.GMS_PACKAGE_NAME) return
        ConsentRecovery.clear(context, app)
        val manager = AccountManager.get(context)
        locked(context) {
            for (account in manager.getAccountsByType(AuthConstants.DEFAULT_ACCOUNT_TYPE)) {
                if (manager.count(account, app) == 0 && revision(context, account, app) == null) continue
                manager.advance(account, app)
                manager.setUserData(account, RESET + app, "1")
                for (key in manager.keys(account, app)) manager.clear(account, key)
            }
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
        manager.advance(account, app)
        ConsentRecovery.clear(context, app, account)
        manager.setUserData(account, RESET + app, "1")
        for (key in manager.keys(account, app)) manager.clear(account, key)
        if (current.cached) AuthDiagnostics.record(context, app, AuthEvent.INVALIDATED)
        if (Build.VERSION.SDK_INT >= 26 && current.visible) {
            manager.setAccountVisibility(account, app, AccountManager.VISIBILITY_USER_MANAGED_NOT_VISIBLE)
        }
        list(context, account, app).isEmpty()
    }
}

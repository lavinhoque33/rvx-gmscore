/*
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.auth

import android.accounts.Account
import android.accounts.AccountManager
import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import androidx.core.os.BundleCompat
import org.microg.gms.ui.UnpackingRedirectActivity
import java.util.UUID

private const val LIFETIME = 5 * 60_000L
private const val ID = "consent_review_id"
private const val TARGET = "review_target"
private const val REGISTER = "register"
private const val PENDING = "pending"
private const val CLEAR = "clear"
private const val OPEN = "open"
private const val RESUME = "resume"
private const val CONSUME = "consume"
private const val DISMISS = "dismiss"

/** One live dashboard action per requester. Client recovery intents are never held or cancelled here. */
internal class ReviewQueue<T : Any>(private val clock: () -> Long, private val cancel: (T) -> Unit) {
    private class Entry<T>(val id: String, val target: T, val created: Long, var opened: Boolean = false)
    private val entries = linkedMapOf<String, Entry<T>>()

    @Synchronized
    fun register(pkg: String, id: String, target: T) {
        prune()
        clear(pkg)
        if (entries.size >= 32) clear(entries.keys.first())
        entries[pkg] = Entry(id, target, clock())
    }

    @Synchronized
    fun prune(): Long? {
        val now = clock()
        val iterator = entries.values.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (now - entry.created !in 0 until LIFETIME) {
                iterator.remove()
                cancel(entry.target)
            }
        }
        return entries.values.firstOrNull()?.let { LIFETIME - (now - it.created) }
    }

    @Synchronized
    fun pending(pkg: String): T? {
        prune()
        return entries[pkg]?.takeUnless { it.opened }?.target
    }

    @Synchronized
    fun open(id: String, restoring: Boolean): Boolean {
        prune()
        val entry = entries.values.firstOrNull { it.id == id } ?: return false
        if (entry.opened != restoring) return false
        entry.opened = true
        return true
    }

    @Synchronized
    fun remove(id: String, approving: Boolean): Boolean {
        prune()
        val entry = entries.entries.firstOrNull { it.value.id == id } ?: return false
        if (approving && !entry.value.opened) return false
        clear(entry.key)
        return true
    }

    @Synchronized
    fun clear(pkg: String) {
        entries.remove(pkg)?.let { cancel(it.target) }
    }
}

/** Private IPC holds only the dashboard capability, never account credentials or an authenticator callback. */
internal class ConsentRecoveryProvider : ContentProvider() {
    private val queue = ReviewQueue(SystemClock::elapsedRealtime, PendingIntent::cancel)
    private val handler = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: android.os.Message) {
            queue.prune()?.let { sendEmptyMessageDelayed(0, it) }
        }
    }

    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (Binder.getCallingUid() != Process.myUid() || arg == null) return null
        when (method) {
            REGISTER -> {
                val id = extras?.getString(ID) ?: return null
                val target = BundleCompat.getParcelable(extras, TARGET, PendingIntent::class.java) ?: return null
                queue.register(arg, id, target)
                if (!handler.hasMessages(0)) handler.sendEmptyMessageDelayed(0, LIFETIME)
            }
            PENDING -> return Bundle().apply { putParcelable(TARGET, queue.pending(arg)) }
            CLEAR -> queue.clear(arg)
            OPEN, RESUME -> if (!queue.open(arg, method == RESUME)) return null
            CONSUME, DISMISS -> if (!queue.remove(arg, method == CONSUME)) return null
            else -> return null
        }
        return Bundle.EMPTY
    }

    override fun getType(uri: Uri): Nothing? = null
    override fun insert(uri: Uri, values: ContentValues?): Nothing? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Nothing? = null
}

internal class ReviewPermissionActivity : AskPermissionActivity()

internal object ConsentRecovery {
    private fun call(context: Context, method: String, arg: String, extras: Bundle? = null): Bundle? {
        val identity = Binder.clearCallingIdentity()
        return try {
            val uri = Uri.parse("content://${context.packageName}.consent-recovery")
            context.contentResolver.call(uri, method, arg, extras)
        } catch (_: IllegalArgumentException) {
            null // Unavailable provider: dashboard recovery fails closed, client flow stays independent.
        } catch (_: SecurityException) {
            null
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
    }

    @JvmStatic
    fun registerClient(context: Context, pkg: String, client: Intent) {
        val review = Intent(client).setClass(context, ReviewPermissionActivity::class.java)
        review.putExtra(AccountManager.KEY_ACCOUNT_AUTHENTICATOR_RESPONSE, null as Bundle?)
        register(context, pkg, review)
        client.putExtra(ID, review.getStringExtra(ID))
    }

    @JvmStatic
    fun offerSignIn(context: Context, pkg: String, account: Account, service: String, clientId: String?,
                    email: String?, profile: String?, route: AuthRoute) {
        val request = try {
            ConsentRequest.signIn(context, pkg, account, service, clientId, email, profile, route)
        } catch (_: PackageManager.NameNotFoundException) {
            return
        } catch (_: SecurityException) {
            return
        } catch (_: IllegalArgumentException) {
            return
        }
        val review = Intent(context, ReviewPermissionActivity::class.java)
        request.attach(review)
        review.putExtra(AccountManager.KEY_ACCOUNT_AUTHENTICATOR_RESPONSE, null as Bundle?)
        review.putExtra(AskPermissionActivity.EXTRA_CONSENT_DATA, null as ByteArray?)
        register(context, pkg, review)
    }

    private fun register(context: Context, pkg: String, review: Intent) {
        val id = UUID.randomUUID().toString()
        review.putExtra(ID, id)
        val target = UnpackingRedirectActivity.createUniquePendingIntent(context, review)
        val extras = Bundle().apply {
            putString(ID, id)
            putParcelable(TARGET, target)
        }
        if (call(context, REGISTER, pkg, extras) == null) target.cancel()
    }

    @JvmStatic
    fun pending(context: Context, pkg: String): PendingIntent? {
        val result = call(context, PENDING, pkg) ?: return null
        return BundleCompat.getParcelable(result, TARGET, PendingIntent::class.java)
    }

    @JvmStatic
    fun clear(context: Context, pkg: String) {
        call(context, CLEAR, pkg)
    }

    @JvmStatic
    fun open(context: Context, intent: Intent, restoring: Boolean): Boolean {
        val id = intent.getStringExtra(ID) ?: return false
        return call(context, if (restoring) RESUME else OPEN, id) != null
    }

    @JvmStatic
    fun consume(context: Context, intent: Intent): Boolean {
        val id = intent.getStringExtra(ID) ?: return false
        return call(context, CONSUME, id) != null
    }

    @JvmStatic
    fun dismiss(context: Context, intent: Intent) {
        intent.getStringExtra(ID)?.let { call(context, DISMISS, it) }
    }
}

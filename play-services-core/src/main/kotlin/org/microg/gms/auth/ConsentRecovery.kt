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

private const val ACCOUNT = "account_key"
private const val REQUEST = "request_key"
private const val ID = "consent_review_id"
private const val TARGET = "review_target"
private const val REGISTER = "register"
private const val PENDING = "pending"
private const val CLEAR = "clear"
private const val OPEN = "open"
private const val RESUME = "resume"
private const val CLAIM = "claim"
private const val COMPLETE = "complete"
private const val REJECT = "reject"
private const val FAIL = "fail"
private const val CLIENT = "client"
private const val RESOLVED = "resolved"
private const val ACCEPTED = "accepted"
private const val COUNT = "count"
private const val FAMILY = "family"
private const val SCOPES = "scope_count"
private const val DELEGATED = "delegated"
private const val RELATION = "relation"
private const val COMPARISON = "comparison"

internal class PendingReview(val target: PendingIntent, val count: Int, val info: RequestInfo)
private class ReviewTarget(val intent: PendingIntent, val shape: GrantShape)

private fun Bundle.putInfo(info: RequestInfo) {
    putString(FAMILY, info.family.name)
    info.scopeCount?.let { putInt(SCOPES, it) }
    putBoolean(DELEGATED, info.delegated)
    putString(RELATION, info.relation.name)
}

private fun Bundle.info(): RequestInfo? {
    val family = RequestFamily.entries.firstOrNull { it.name == getString(FAMILY) } ?: return null
    val relation = GrantRelation.entries.firstOrNull { it.name == getString(RELATION) } ?: return null
    return RequestInfo(family, getInt(SCOPES, -1).takeIf { it in 0..100 }, getBoolean(DELEGATED), relation)
}

// These five opaque fields travel only to the same-UID in-memory queue, never to the dashboard or history.
private fun Bundle.shape(): GrantShape? {
    val fields = getStringArray(COMPARISON)?.takeIf { it.size == 5 } ?: return null
    return GrantShape(fields[0], info() ?: return null, fields[1], fields[2], fields[3], fields[4])
}

private fun ReviewKey.bundle() = Bundle().apply {
    putString(ACCOUNT, account)
    putString(REQUEST, request)
}

private fun Bundle.reviewKey(): ReviewKey? {
    return ReviewKey(getString(ACCOUNT) ?: return null, getString(REQUEST) ?: return null)
}

/** Private IPC holds only the dashboard capability, never account credentials or an authenticator callback. */
internal class ConsentRecoveryProvider : ContentProvider() {
    private val queue = ReviewQueue<ReviewTarget>(SystemClock::elapsedRealtime, { it.intent.cancel() }) { pkg, event ->
        AuthDiagnostics.record(requireNotNull(context), pkg, event)
    }
    private val handler = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: android.os.Message) {
            queue.prune()?.let { sendEmptyMessageDelayed(0, it) }
        }
    }

    override fun onCreate() = true

    // A different request may have been approved since this one was queued. Recheck current account state
    // after releasing the queue monitor. Never refresh, grant, or disclose an account by viewing this row.
    private fun pending(pkg: String): Bundle? {
        val head = queue.pending(pkg) ?: return null
        val shape = head.target.shape
        val context = requireNotNull(context)
        val account = AccountManager.get(context).getAccountsByType(AuthConstants.DEFAULT_ACCOUNT_TYPE)
            .firstOrNull { GrantIdentity.digestFields(it.name, it.type) == head.key.account }
        val relation = account?.let { LocalAccess.relation(context, it, pkg, shape) } ?: GrantRelation.UNKNOWN
        return Bundle().apply {
            putParcelable(TARGET, head.target.intent)
            putInt(COUNT, head.count)
            putInfo(shape.info.withRelation(relation))
        }
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (Binder.getCallingUid() != Process.myUid() || arg == null) return null
        when (method) {
            REGISTER -> {
                val id = extras?.getString(ID) ?: return null
                val target = BundleCompat.getParcelable(extras, TARGET, PendingIntent::class.java) ?: return null
                val key = extras.reviewKey() ?: return null
                val shape = RecentRequests.remember(extras.shape() ?: return null)
                val pinned = queue.register(arg, key, id, ReviewTarget(target, shape))
                if (!handler.hasMessages(0)) handler.sendEmptyMessageDelayed(0, REVIEW_LIFETIME)
                return Bundle().apply { putString(ID, pinned) }
            }
            PENDING -> return pending(arg)
            CLEAR -> queue.clear(arg, extras?.getString(ACCOUNT))
            RESOLVED -> queue.resolved(arg, extras?.reviewKey() ?: return null)
            CLIENT -> queue.handledByClient(arg)
            OPEN, RESUME -> return Bundle().apply { putBoolean(ACCEPTED, queue.open(arg, method == RESUME)) }
            CLAIM -> return Bundle().apply { putBoolean(ACCEPTED, queue.claim(arg)) }
            COMPLETE -> queue.finish(arg, null)
            REJECT -> queue.finish(arg, AuthEvent.REVIEW_REJECTED)
            FAIL -> queue.finish(arg, AuthEvent.REVIEW_FAILED)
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
    fun registerClient(context: Context, request: ConsentRequest, client: Intent, manager: AuthManager) {
        val review = Intent(client).setClass(context, ReviewPermissionActivity::class.java)
        review.putExtra(AccountManager.KEY_ACCOUNT_AUTHENTICATOR_RESPONSE, null as Bundle?)
        client.putExtra(ID, register(context, request, review, manager.reviewShape()))
    }

    @JvmStatic
    fun offerSignIn(context: Context, pkg: String, manager: AuthManager, clientId: String?) {
        val request = signIn(context, pkg, manager.account, manager.service, clientId, manager.includeEmail,
            manager.includeProfile, manager.route) ?: return
        val review = Intent(context, ReviewPermissionActivity::class.java)
        request.attach(review)
        review.putExtra(AccountManager.KEY_ACCOUNT_AUTHENTICATOR_RESPONSE, null as Bundle?)
        review.putExtra(AskPermissionActivity.EXTRA_CONSENT_DATA, null as ByteArray?)
        register(context, request, review, manager.reviewShape())
    }

    @JvmStatic
    fun resolved(context: Context, pkg: String, account: Account, service: String, clientId: String?,
                 email: String?, profile: String?, route: AuthRoute) {
        val request = signIn(context, pkg, account, service, clientId, email, profile, route) ?: return
        call(context, RESOLVED, pkg, request.reviewKey.bundle())
    }

    private fun signIn(context: Context, pkg: String, account: Account, service: String, clientId: String?,
                       email: String?, profile: String?, route: AuthRoute) = try {
        ConsentRequest.signIn(context, pkg, account, service, clientId, email, profile, route)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } catch (_: SecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun register(context: Context, request: ConsentRequest, review: Intent, shape: GrantShape): String? {
        val id = UUID.randomUUID().toString()
        review.putExtra(ID, id)
        val target = UnpackingRedirectActivity.createUniquePendingIntent(context, review)
        val extras = request.reviewKey.bundle().apply {
            putString(ID, id)
            putParcelable(TARGET, target)
            putInfo(shape.info)
            putStringArray(COMPARISON, arrayOf(shape.key, shape.caller, shape.client, shape.delegation, shape.claims))
        }
        val result = call(context, REGISTER, request.requester, extras)
        if (result == null) {
            target.cancel()
            AuthDiagnostics.record(context, request.requester, AuthEvent.REVIEW_FAILED)
        }
        return result?.getString(ID)
    }

    @JvmStatic
    fun pending(context: Context, pkg: String): PendingReview? {
        val result = call(context, PENDING, pkg) ?: return null
        val target = BundleCompat.getParcelable(result, TARGET, PendingIntent::class.java) ?: return null
        return PendingReview(target, result.getInt(COUNT), result.info() ?: return null)
    }

    fun clear(context: Context, pkg: String, account: Account? = null) {
        val filter = account?.let { Bundle().apply { putString(ACCOUNT, GrantIdentity.digestFields(it.name, it.type)) } }
        call(context, CLEAR, pkg, filter)
    }

    @JvmStatic
    fun open(context: Context, intent: Intent, pkg: String, restoring: Boolean): Boolean =
        accept(context, intent, pkg, if (restoring) RESUME else OPEN)

    @JvmStatic
    fun claim(context: Context, intent: Intent, pkg: String): Boolean = accept(context, intent, pkg, CLAIM)

    private fun accept(context: Context, intent: Intent, pkg: String, method: String): Boolean {
        val result = intent.getStringExtra(ID)?.let { call(context, method, it) }
        // A negative reply already has a terminal event (expiry, withdrawal or completion).
        if (result == null) AuthDiagnostics.record(context, pkg, AuthEvent.REVIEW_FAILED)
        return result?.getBoolean(ACCEPTED) == true
    }

    @JvmStatic
    fun handledByClient(context: Context, intent: Intent) {
        intent.getStringExtra(ID)?.let { call(context, CLIENT, it) }
    }

    @JvmStatic
    fun complete(context: Context, intent: Intent) {
        intent.getStringExtra(ID)?.let { call(context, COMPLETE, it) }
    }

    @JvmStatic
    fun dismiss(context: Context, intent: Intent, rejected: Boolean) {
        intent.getStringExtra(ID)?.let { call(context, if (rejected) REJECT else FAIL, it) }
    }
}

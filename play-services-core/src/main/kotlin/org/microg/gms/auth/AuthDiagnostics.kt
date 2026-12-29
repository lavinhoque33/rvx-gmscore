/*
 * Copyright (C) 2026 lavin33
 * SPDX-License-Identifier: Apache-2.0
 * Written by lavin33, 2026-12-04
 * Modified by lavin33, 2026-12-04
 */
package org.microg.gms.auth

import android.content.ContentValues
import android.content.Context
import android.database.SQLException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.microg.gms.accountaction.AuthError
import org.microg.gms.accountaction.DEVICE_MANAGEMENT_ADMIN_PENDING_APPROVAL
import org.microg.gms.accountaction.DEVICE_MANAGEMENT_REQUIRED
import org.microg.gms.accountaction.DEVICE_MANAGEMENT_SCREENLOCK_REQUIRED
import org.microg.gms.common.Constants
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

enum class AuthRoute { DIRECT, ACCOUNT_MANAGER, SIGN_IN, IDENTITY, OTHER }

internal enum class AuthEvent {
    LOCAL_PERMISSION_REQUIRED, TOKEN_WITHHELD, REMOTE_CONSENT_REQUIRED, NOTIFICATION_BLOCKED,
    CACHE_HIT, CACHE_EXPIRED, CACHE_MISS, INVALIDATED, RENEWED,
    MISSING_CREDENTIAL, ACCOUNT_MISSING, NOT_VISIBLE, CONSENT_REQUIRED, REAUTH_REQUIRED,
    NETWORK_ERROR, SERVICE_UNAVAILABLE, ACCESS_DENIED, ACCOUNT_DISABLED, ACCOUNT_DELETED,
    INVALID_SCOPE, INVALID_REQUEST, DEVICE_REQUIRED, UNKNOWN_ERROR,
    REVIEW_APPROVED, REVIEW_NOT_SAVED, REVIEW_EXPIRED, REVIEW_REPLACED, REVIEW_REJECTED, REVIEW_FAILED;

    val isReview: Boolean
        get() = when (this) {
            REVIEW_APPROVED, REVIEW_NOT_SAVED, REVIEW_EXPIRED, REVIEW_REPLACED, REVIEW_REJECTED, REVIEW_FAILED -> true
            else -> false
        }

    val isAttempt: Boolean get() = !isReview && this != NOTIFICATION_BLOCKED

    companion object {
        @JvmStatic
        fun rejection(status: String): AuthEvent = when (status) {
            AuthError.REAUTH -> REAUTH_REQUIRED
            AuthError.CONSENT -> REMOTE_CONSENT_REQUIRED
            "AccountNotPresent" -> ACCOUNT_MISSING
            "NetworkError" -> NETWORK_ERROR
            "ServiceUnavailable" -> SERVICE_UNAVAILABLE
            "AccountDisabled" -> ACCOUNT_DISABLED
            "AccountDeleted" -> ACCOUNT_DELETED
            "AccessDenied", "ServiceDisabled" -> ACCESS_DENIED
            "InvalidScope" -> INVALID_SCOPE
            "BadRequest" -> INVALID_REQUEST
            DEVICE_MANAGEMENT_SCREENLOCK_REQUIRED, DEVICE_MANAGEMENT_REQUIRED,
            DEVICE_MANAGEMENT_ADMIN_PENDING_APPROVAL -> DEVICE_REQUIRED
            else -> UNKNOWN_ERROR
        }
    }
}

internal data class AuthDecision(
    val route: AuthRoute,
    val trust: Boolean,
    val granted: Boolean,
    val request: RequestInfo? = null
) {
    companion object {
        fun decode(
            route: String?, trust: String?, granted: String?,
            family: String? = null, count: String? = null, delegated: String? = null, relation: String? = null
        ): AuthDecision? {
            val source = AuthRoute.entries.firstOrNull { it.name == route } ?: return null
            return AuthDecision(
                source, bit(trust) ?: return null, bit(granted) ?: return null,
                decodeRequest(family, count, delegated, relation)
            )
        }

        private fun decodeRequest(
            family: String?, count: String?, delegated: String?, relation: String?
        ): RequestInfo? {
            val type = RequestFamily.entries.firstOrNull { it.name == family } ?: return null
            val comparison = GrantRelation.entries.firstOrNull { it.name == relation } ?: return null
            val scopes = count?.let {
                val number = it.toIntOrNull() ?: return null
                if (number !in 0..100 || number.toString() != it) return null
                number
            }
            return RequestInfo(type, scopes, bit(delegated) ?: return null, comparison)
        }

        private fun bit(value: String?) = when (value) {
            "1" -> true
            "0" -> false
            else -> null
        }
    }
}

internal data class AuthObservation(val event: AuthEvent, val time: Long, val decision: AuthDecision? = null)

internal data class AuthSnapshot(
    val cache: AuthObservation? = null,
    val success: Long = 0,
    val failure: AuthObservation? = null,
    val history: List<AuthObservation> = emptyList(),
    val available: Boolean = true,
    val latest: AuthObservation? = history.firstOrNull { it.event.isAttempt },
    val notification: AuthObservation? = history.firstOrNull { it.event == AuthEvent.NOTIFICATION_BLOCKED },
    val review: AuthObservation? = history.firstOrNull { it.event.isReview }
)

private const val HISTORY_LIMIT = 12
private const val APP_LIMIT = 256

internal enum class AuthStage { CACHE, LOCAL, SUCCESS, FAILURE, NOTIFICATION, REVIEW }

// Use the same classification for pruning and replay, regardless of the recording entry point.
private fun AuthEvent.stage(requested: AuthStage) = when {
    isReview -> AuthStage.REVIEW
    this == AuthEvent.NOTIFICATION_BLOCKED -> AuthStage.NOTIFICATION
    this == AuthEvent.LOCAL_PERMISSION_REQUIRED || this == AuthEvent.TOKEN_WITHHELD -> AuthStage.LOCAL
    else -> requested
}

internal class AuthHistory {
    private var latest: AuthObservation? = null
    private var notification: AuthObservation? = null
    private var review: AuthObservation? = null
    private var cache: AuthObservation? = null
    private var failure: AuthObservation? = null
    private var success = 0L
    private val history = ArrayList<AuthObservation>(HISTORY_LIMIT)

    // Read in insertion order, newest first. Do not compare wall clocks across clock corrections.
    fun accept(stage: AuthStage, observation: AuthObservation) {
        if (history.size < HISTORY_LIMIT) history.add(observation)
        if (latest == null && observation.event.isAttempt) latest = observation
        when (observation.event.stage(stage)) {
            AuthStage.CACHE -> if (cache == null) cache = observation
            AuthStage.SUCCESS -> if (success == 0L) success = observation.time
            AuthStage.FAILURE -> if (failure == null) failure = observation
            AuthStage.NOTIFICATION -> if (notification == null) notification = observation
            AuthStage.REVIEW -> if (review == null) review = observation
            AuthStage.LOCAL -> Unit
        }
    }

    fun snapshot() = AuthSnapshot(
        cache, success, failure, history, latest = latest, notification = notification, review = review
    )
}

private class AuthStore(context: Context) : SQLiteOpenHelper(context, "rvx_auth_health.db", null, 3) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE events(pkg TEXT, time INTEGER, stage TEXT, code TEXT, " +
            "route TEXT, trust INTEGER, granted INTEGER, family TEXT, scope_count INTEGER, " +
            "delegated INTEGER, relation TEXT)")
        db.execSQL("CREATE INDEX client ON events(pkg)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE events ADD COLUMN route TEXT")
            db.execSQL("ALTER TABLE events ADD COLUMN trust INTEGER")
            db.execSQL("ALTER TABLE events ADD COLUMN granted INTEGER")
            // Only renewal() wrote FAILURE. Do not erase the last known remote rejection on an upgrade.
            db.execSQL("UPDATE events SET code='REMOTE_CONSENT_REQUIRED' " +
                "WHERE code='CONSENT_REQUIRED' AND stage='FAILURE'")
        }
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE events ADD COLUMN family TEXT")
            db.execSQL("ALTER TABLE events ADD COLUMN scope_count INTEGER")
            db.execSQL("ALTER TABLE events ADD COLUMN delegated INTEGER")
            db.execSQL("ALTER TABLE events ADD COLUMN relation TEXT")
        }
    }

    fun append(pkg: String, time: Long, stage: AuthStage, event: AuthEvent, decision: AuthDecision?) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val size = if (decision == null) 4 else if (decision.request == null) 7 else 11
            val id = db.insertOrThrow("events", null, ContentValues(size).apply {
                put("pkg", pkg)
                put("time", time)
                put("stage", event.stage(stage).name)
                put("code", event.name)
                if (decision != null) {
                    put("route", decision.route.name)
                    put("trust", decision.trust)
                    put("granted", decision.granted)
                    decision.request?.let { request ->
                        put("family", request.family.name)
                        put("scope_count", request.scopeCount)
                        put("delegated", request.delegated)
                        put("relation", request.relation.name)
                    }
                }
            })
            // Keep one latest observation per stage even if a burst of cache hits rotates the timeline.
            db.execSQL("DELETE FROM events WHERE pkg=?1 AND rowid < (SELECT rowid FROM events WHERE pkg=?1 " +
                "ORDER BY rowid DESC LIMIT 1 OFFSET ${HISTORY_LIMIT - 1}) AND rowid NOT IN " +
                "(SELECT max(rowid) FROM events WHERE pkg=?1 GROUP BY stage)", arrayOf(pkg))
            if (id % 64L == 0L) {
                db.execSQL("DELETE FROM events WHERE pkg IN (SELECT pkg FROM events GROUP BY pkg " +
                    "ORDER BY max(rowid) DESC LIMIT -1 OFFSET $APP_LIMIT)")
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun read(pkg: String): AuthSnapshot {
        val history = AuthHistory()
        val query = "SELECT stage,code,time,route,trust,granted,family,scope_count,delegated,relation " +
            "FROM events WHERE pkg=? ORDER BY rowid DESC"
        readableDatabase.rawQuery(query, arrayOf(pkg)).use { cursor ->
            while (cursor.moveToNext()) {
                val source = cursor.getString(0)
                val code = cursor.getString(1)
                val stage = AuthStage.entries.firstOrNull { it.name == source } ?: continue
                val event = AuthEvent.entries.firstOrNull { it.name == code } ?: continue
                val decision = AuthDecision.decode(
                    cursor.getString(3), cursor.getString(4), cursor.getString(5),
                    cursor.getString(6), cursor.getString(7), cursor.getString(8), cursor.getString(9)
                )
                history.accept(stage, AuthObservation(event, cursor.getLong(2), decision))
            }
        }
        return history.snapshot()
    }
}

/** App-local only. No account, token, scope, server text or caller-supplied display label enters this store. */
internal object AuthDiagnostics {
    private val writer = ThreadPoolExecutor(
        0, 1, 30, TimeUnit.SECONDS, ArrayBlockingQueue(128), ThreadPoolExecutor.DiscardOldestPolicy()
    )
    private var instance: AuthStore? = null

    @Synchronized
    private fun store(context: Context) = instance ?: AuthStore(context.applicationContext).also { instance = it }

    @JvmStatic
    fun record(context: Context, pkg: String?, event: AuthEvent) = record(context, pkg, event, null)

    @JvmStatic
    fun record(context: Context, pkg: String?, event: AuthEvent, decision: AuthDecision?) {
        val stage = when (event) {
            AuthEvent.CACHE_HIT, AuthEvent.CACHE_EXPIRED, AuthEvent.CACHE_MISS, AuthEvent.INVALIDATED -> AuthStage.CACHE
            else -> AuthStage.LOCAL
        }
        append(context, pkg, stage, event, decision)
    }

    @JvmStatic
    fun renewal(context: Context, pkg: String?, event: AuthEvent) = renewal(context, pkg, event, null)

    @JvmStatic
    fun renewal(context: Context, pkg: String?, event: AuthEvent, decision: AuthDecision?) {
        val stage = if (event == AuthEvent.RENEWED) AuthStage.SUCCESS else AuthStage.FAILURE
        append(context, pkg, stage, event, decision)
    }

    private fun append(context: Context, pkg: String?, stage: AuthStage, event: AuthEvent, decision: AuthDecision?) {
        if (event == AuthEvent.CONSENT_REQUIRED) return
        if (pkg == null || pkg == context.packageName || pkg == Constants.GMS_PACKAGE_NAME ||
            pkg.length > 255 || !AccountPolicy.validPackage(pkg)) return
        val app = context.applicationContext
        val time = System.currentTimeMillis()
        writer.execute {
            try {
                store(app).append(pkg, time, stage, event, if (event.isReview) null else decision)
            } catch (_: SQLException) {
                // Failure to record diagnostics must not interrupt sign-in.
            }
        }
    }

    fun read(context: Context, pkg: String): AuthSnapshot = try {
        store(context).read(pkg)
    } catch (_: SQLException) {
        AuthSnapshot(available = false)
    }
}

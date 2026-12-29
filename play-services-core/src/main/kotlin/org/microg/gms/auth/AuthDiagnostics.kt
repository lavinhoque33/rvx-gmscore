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

internal enum class AuthEvent {
    CACHE_HIT, CACHE_EXPIRED, CACHE_MISS, INVALIDATED, RENEWED,
    MISSING_CREDENTIAL, ACCOUNT_MISSING, NOT_VISIBLE, CONSENT_REQUIRED, REAUTH_REQUIRED,
    NETWORK_ERROR, SERVICE_UNAVAILABLE, ACCESS_DENIED, ACCOUNT_DISABLED, ACCOUNT_DELETED,
    INVALID_SCOPE, INVALID_REQUEST, DEVICE_REQUIRED, UNKNOWN_ERROR;

    companion object {
        @JvmStatic
        fun rejection(status: String): AuthEvent = when (status) {
            AuthError.REAUTH -> REAUTH_REQUIRED
            AuthError.CONSENT -> CONSENT_REQUIRED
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

internal data class AuthObservation(val event: AuthEvent, val time: Long)

internal data class AuthSnapshot(
    val cache: AuthObservation? = null,
    val success: Long = 0,
    val failure: AuthObservation? = null,
    val history: List<AuthObservation> = emptyList(),
    val available: Boolean = true
) {
    val latest: AuthObservation? get() = history.firstOrNull()
}

private const val HISTORY_LIMIT = 12
private const val APP_LIMIT = 256

// A local permission decision and a rejected renewal may have the same label. Only the latter is a network failure.
internal enum class AuthStage { CACHE, LOCAL, SUCCESS, FAILURE }

internal class AuthHistory {
    private var cache: AuthObservation? = null
    private var failure: AuthObservation? = null
    private var success = 0L
    private val history = ArrayList<AuthObservation>(HISTORY_LIMIT)

    // Read in insertion order, newest first. Do not compare wall clocks across clock corrections.
    fun accept(stage: AuthStage, observation: AuthObservation) {
        if (history.size < HISTORY_LIMIT) history.add(observation)
        when (stage) {
            AuthStage.CACHE -> if (cache == null) cache = observation
            AuthStage.SUCCESS -> if (success == 0L) success = observation.time
            AuthStage.FAILURE -> if (failure == null) failure = observation
            AuthStage.LOCAL -> Unit
        }
    }

    fun snapshot() = AuthSnapshot(cache, success, failure, history)
}

private class AuthStore(context: Context) : SQLiteOpenHelper(context, "rvx_auth_health.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE events(pkg TEXT, time INTEGER, stage TEXT, code TEXT)")
        db.execSQL("CREATE INDEX client ON events(pkg)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun append(pkg: String, time: Long, stage: AuthStage, event: AuthEvent) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val id = db.insertOrThrow("events", null, ContentValues(4).apply {
                put("pkg", pkg)
                put("time", time)
                put("stage", stage.name)
                put("code", event.name)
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
        readableDatabase.rawQuery("SELECT stage,code,time FROM events WHERE pkg=? ORDER BY rowid DESC",
            arrayOf(pkg)).use { cursor ->
            while (cursor.moveToNext()) {
                val source = cursor.getString(0)
                val code = cursor.getString(1)
                val stage = AuthStage.entries.firstOrNull { it.name == source } ?: continue
                val event = AuthEvent.entries.firstOrNull { it.name == code } ?: continue
                history.accept(stage, AuthObservation(event, cursor.getLong(2)))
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
    fun record(context: Context, pkg: String?, event: AuthEvent) {
        val stage = when (event) {
            AuthEvent.CACHE_HIT, AuthEvent.CACHE_EXPIRED, AuthEvent.CACHE_MISS, AuthEvent.INVALIDATED -> AuthStage.CACHE
            else -> AuthStage.LOCAL
        }
        append(context, pkg, stage, event)
    }

    @JvmStatic
    fun renewal(context: Context, pkg: String?, event: AuthEvent) {
        val stage = if (event == AuthEvent.RENEWED) AuthStage.SUCCESS else AuthStage.FAILURE
        append(context, pkg, stage, event)
    }

    private fun append(context: Context, pkg: String?, stage: AuthStage, event: AuthEvent) {
        if (pkg == null || pkg == context.packageName || pkg == Constants.GMS_PACKAGE_NAME ||
            pkg.length > 255 || !AccountPolicy.validPackage(pkg)) return
        val app = context.applicationContext
        val time = System.currentTimeMillis()
        writer.execute {
            try {
                store(app).append(pkg, time, stage, event)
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

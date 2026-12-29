/*
 * Modified by lavin33, 2026-12-04
 */
package org.microg.gms.gcm

import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.database.SQLException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.PendingIntentCompat
import com.google.android.gms.R
import org.microg.gms.checkin.CheckinPreferences
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

data class ConnectionEvent(val time: Long, val label: Int)

data class DeliveryHealth(val received: Long, val dispatched: Long, val failures: Long, val lastError: Int)

// Only these stable names go to disk. Resource IDs can change across updates.
internal enum class TransportEvent(val label: Int) {
    CONNECTED(R.string.rvx_transport_connected),
    DISCONNECTED(R.string.rvx_transport_disconnected),
    CONNECT_FAILED(R.string.rvx_transport_connect_failed),
    LOGIN_FAILED(R.string.rvx_transport_login_failed),
    TIMEOUT(R.string.rvx_transport_timeout),
    IO_FAILED(R.string.rvx_transport_io_failed),
    SWITCHED(R.string.rvx_transport_switched),
    BLOCKED(R.string.rvx_transport_blocked),
    RECEIVED(R.string.rvx_transport_received),
    DISPATCHED(R.string.rvx_transport_dispatched),
    NO_ROUTE(R.string.rvx_transport_no_route),
    NOT_ALLOWED(R.string.rvx_transport_not_allowed),
    UNAVAILABLE(R.string.rvx_transport_unavailable),
    SEND_FAILED(R.string.rvx_transport_send_failed),
    REGISTERED(R.string.rvx_transport_registered),
    REGISTER_FAILED(R.string.rvx_transport_register_failed),
    INTERNAL_REGISTERED(R.string.rvx_internal_registered),
    ACCOUNT_REGISTRATION_FAILED(R.string.rvx_account_registration_failed),
    ACCOUNT_REGISTRATION_THROTTLED(R.string.rvx_account_registration_throttled),
    CERT_REGISTRATION_FAILED(R.string.rvx_cert_registration_failed),
    CERT_SCOPE_REJECTED(R.string.rvx_cert_scope_rejected),
    CERT_REGISTRATION_THROTTLED(R.string.rvx_cert_registration_throttled),
    LOCK_REGISTRATION_FAILED(R.string.rvx_lock_registration_failed),
    LOCK_REGISTRATION_THROTTLED(R.string.rvx_lock_registration_throttled),
    DEVICE_KEY_REJECTED(R.string.rvx_device_key_rejected),
    DEVICE_KEY_UNAVAILABLE(R.string.rvx_device_key_unavailable),
    THROTTLED(R.string.rvx_transport_throttled),
    CHECKED_IN(R.string.rvx_transport_checked_in),
    CHECKIN_FAILED(R.string.rvx_transport_checkin_failed);

    companion object {
        private val codes = values().associateBy { it.name }
        fun decode(code: String?): TransportEvent? = codes[code]
    }
}

private const val HISTORY_LIMIT = 64
private const val APP_LIMIT = 256
private const val ALERT_ID = 0x4d4353
private const val CHANNEL = "mcs_restrictions"
private val emptyHealth = DeliveryHealth(0, 0, 0, 0)

internal fun healthPackage(value: String?): String? {
    if (value == null || value.length !in 1..255) return null
    var first = true
    for (c in value) {
        when {
            c in 'a'..'z' || c in 'A'..'Z' -> first = false
            first -> return null
            c == '.' -> first = true
            c != '_' && c !in '0'..'9' -> return null
        }
    }
    return value.takeUnless { first }
}

private class Store(context: Context) : SQLiteOpenHelper(context, "rvx_transport.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE events(time INTEGER, code TEXT)")
        db.execSQL("CREATE TABLE delivery(pkg TEXT PRIMARY KEY, received INTEGER, dispatched INTEGER," +
            " failures INTEGER, error TEXT, seq INTEGER)")
        db.execSQL("CREATE TABLE alert(time INTEGER)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun append(time: Long, event: TransportEvent, pkg: String?): Boolean {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("INSERT INTO events VALUES(?, ?)", arrayOf(time, event.name))
            db.execSQL("DELETE FROM events WHERE rowid <= last_insert_rowid() - $HISTORY_LIMIT")
            if (pkg != null) {
                db.execSQL("INSERT OR IGNORE INTO delivery(pkg) VALUES(?)", arrayOf(pkg))
                val seq = "seq=(SELECT max(rowid) FROM events) WHERE pkg=?"
                when (event) {
                    TransportEvent.RECEIVED ->
                        db.execSQL("UPDATE delivery SET received=?, $seq", arrayOf(time, pkg))
                    TransportEvent.DISPATCHED ->
                        db.execSQL("UPDATE delivery SET dispatched=?, $seq", arrayOf(time, pkg))
                    TransportEvent.NO_ROUTE, TransportEvent.NOT_ALLOWED, TransportEvent.UNAVAILABLE,
                    TransportEvent.SEND_FAILED -> db.execSQL(
                        "UPDATE delivery SET failures=coalesce(failures,0)+1, error=?, $seq",
                        arrayOf(event.name, pkg)
                    )
                    else -> db.execSQL("UPDATE delivery SET $seq", arrayOf(pkg))
                }
                db.execSQL("DELETE FROM delivery WHERE seq <= (SELECT seq FROM delivery " +
                    "ORDER BY seq DESC LIMIT 1 OFFSET $APP_LIMIT)")
            }
            var alert = false
            if (event == TransportEvent.BLOCKED) {
                db.execSQL("DELETE FROM alert WHERE time <= ? OR time > ?", arrayOf(time - 86_400_000L, time))
                db.execSQL("INSERT INTO alert SELECT ? WHERE NOT EXISTS(SELECT 1 FROM alert)", arrayOf(time))
                db.rawQuery("SELECT changes()", null).use { alert = it.moveToFirst() && it.getInt(0) > 0 }
            }
            db.setTransactionSuccessful()
            return alert
        } finally {
            db.endTransaction()
        }
    }
}

object ConnectionHealth {
    // Never block the socket or broadcast thread on another process or a full diagnostics queue.
    private val writer = ThreadPoolExecutor(
        0, 1, 30, TimeUnit.SECONDS, ArrayBlockingQueue(128), ThreadPoolExecutor.DiscardOldestPolicy()
    )
    private var instance: Store? = null

    @Synchronized
    private fun store(context: Context) = instance ?: Store(context.applicationContext).also { instance = it }

    fun reconnect(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetworkInfo ?: return false
        if (!network.isConnected || !CheckinPreferences.isEnabled(context) ||
            !GcmPrefs.get(context).isEnabledFor(network)) return false
        return try {
            context.sendBroadcast(Intent(TriggerReceiver.MANUAL, null, context, TriggerReceiver::class.java))
            true
        } catch (_: SecurityException) {
            false
        }
    }

    fun history(context: Context): List<ConnectionEvent> = try {
        val db = store(context).readableDatabase
        db.rawQuery("SELECT time, code FROM events ORDER BY rowid DESC LIMIT $HISTORY_LIMIT", null).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val event = TransportEvent.decode(cursor.getString(1)) ?: continue
                    add(ConnectionEvent(cursor.getLong(0), event.label))
                }
            }
        }
    } catch (_: SQLException) {
        emptyList()
    }

    fun delivery(context: Context, packageName: String): DeliveryHealth = try {
        store(context).readableDatabase.rawQuery(
            "SELECT received, dispatched, failures, error FROM delivery WHERE pkg=?", arrayOf(packageName)
        ).use { c ->
            if (!c.moveToFirst()) emptyHealth else DeliveryHealth(
                c.getLong(0), c.getLong(1), c.getLong(2), TransportEvent.decode(c.getString(3))?.label ?: 0
            )
        }
    } catch (_: SQLException) {
        emptyHealth
    }

    @JvmStatic
    @JvmOverloads
    @JvmName("record")
    internal fun record(context: Context, event: TransportEvent, packageName: String? = null) {
        val app = context.applicationContext
        val time = System.currentTimeMillis()
        val pkg = healthPackage(packageName)
        writer.execute {
            try {
                val alert = store(app).append(time, event, pkg)
                if (alert) showRestriction(app)
                if (event == TransportEvent.CONNECTED) clearRestriction(app)
            } catch (_: SQLException) {
                // Diagnostics are optional even when storage is full.
            } catch (_: SecurityException) {
                // Notifications may be blocked.
            }
        }
    }

    @JvmStatic
    fun clearRestriction(context: Context) {
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(ALERT_ID)
    }

    private fun showRestriction(context: Context) {
        if (Build.VERSION.SDK_INT < 28) return
        val activity = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        if (!activity.isBackgroundRestricted || !GcmPrefs.get(context).isEnabled ||
            !CheckinPreferences.isEnabled(context)) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (!manager.areNotificationsEnabled()) return
        val settings = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
        if (settings.resolveActivity(context.packageManager) == null) return
        val title = context.getString(R.string.rvx_transport_channel)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, title, NotificationManager.IMPORTANCE_LOW))
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle(context.getString(R.string.rvx_transport_blocked))
            .setContentText(context.getString(R.string.rvx_transport_help))
            .setContentIntent(PendingIntentCompat.getActivity(context, ALERT_ID, settings, 0, false))
            .setAutoCancel(true).setOnlyAlertOnce(true).build()
        manager.notify(ALERT_ID, notification)
    }
}

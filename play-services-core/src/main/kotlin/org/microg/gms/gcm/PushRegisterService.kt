/*
 * SPDX-FileCopyrightText: 2020, microG Project Team
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */
package org.microg.gms.gcm

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.*
import android.util.Log
import androidx.legacy.content.WakefulBroadcastReceiver
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import org.microg.gms.checkin.CheckinPreferences
import org.microg.gms.checkin.CheckinService
import org.microg.gms.checkin.LastCheckinInfo
import org.microg.gms.common.ForegroundServiceContext
import org.microg.gms.common.PackageUtils
import org.microg.gms.gcm.GcmConstants.*
import org.microg.gms.ui.AskPushPermission
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

private const val TAG = "GmsGcmRegister"

private suspend fun ensureCheckinIsUpToDate(context: Context) {
    if (!CheckinPreferences.isEnabled(context)) throw RuntimeException("Checkin disabled")
    val info = LastCheckinInfo.read(context)
    val usable = info.androidId != 0L && info.securityToken != 0L && info.lastCheckin > 0
    if (!usable || info.lastCheckin < System.currentTimeMillis() - CheckinService.MAX_VALID_CHECKIN_AGE) {
        val resultData: Bundle = suspendCoroutine { continuation ->
            val intent = Intent(context, CheckinService::class.java)
            val continued = AtomicBoolean(false)
            intent.putExtra(CheckinService.EXTRA_RESULT_RECEIVER, object : ResultReceiver(null) {
                override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                    if (continued.compareAndSet(false, true)) continuation.resume(resultData ?: Bundle.EMPTY)
                }
            })
            ForegroundServiceContext(context).startService(intent)
            Handler().postDelayed({
                if (continued.compareAndSet(false, true)) continuation.resume(Bundle.EMPTY)
            }, 10000L)
        }
        if (!usable && resultData.getLong(CheckinService.EXTRA_NEW_CHECKIN_TIME) == 0L) {
            throw RuntimeException("No checkin available")
        }
    }
}

suspend fun ensureAppRegistrationAllowed(context: Context, database: GcmDatabase, packageName: String) {
    if (!GcmPrefs.get(context).isEnabled) throw RuntimeException("GCM disabled")
    val app = database.getApp(packageName)
    if (app == null && GcmPrefs.get(context).confirmNewApps) {
        val accepted: Boolean = suspendCoroutine { continuation ->
            val i = Intent(context, AskPushPermission::class.java)
            i.putExtra(AskPushPermission.EXTRA_REQUESTED_PACKAGE, packageName)
            i.putExtra(AskPushPermission.EXTRA_RESULT_RECEIVER, object : ResultReceiver(null) {
                override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                    continuation.resume(resultCode == Activity.RESULT_OK)
                }
            })
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            i.addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
            i.addFlags(Intent.FLAG_ACTIVITY_BROUGHT_TO_FRONT)
            context.startActivity(i)
        }
        if (!accepted) {
            throw RuntimeException("Push permission not granted")
        }
    } else if (app?.allowRegister == false) {
        throw RuntimeException("Push permission not granted")
    }
}

suspend fun completeRegisterRequest(context: Context, database: GcmDatabase, request: RegisterRequest, requestId: String? = null): Bundle = suspendCoroutine { continuation ->
    PushRegisterManager.completeRegisterRequest(context, database, requestId, request) {
        val errorMsg = it.getString(EXTRA_ERROR)
        if (errorMsg != null) Log.w(TAG, "completeRegisterRequest: request returned an error")
        if (errorMsg == PushRegisterManager.attachRequestId(ERROR_INVALID_FID, requestId) && !request.delete) {
            Log.d(TAG, "completeRegisterRequest register error, You need to call delete first before you can re-register")
            request.delete = true
            request.response
            request.delete = false
            PushRegisterManager.completeRegisterRequest(context, database, requestId, request) { result ->
                continuation.resume(result)
            }
        } else {
            continuation.resume(it)
        }
    }
}

private val Intent.requestId: String?
    get() {
        val kid = getStringExtra(EXTRA_KID) ?: return null
        if (!kid.startsWith("|ID|")) return null
        return kid.substring(4).substringBefore('|').ifEmpty { null }
    }

private val Intent.appPackageName: String?
    get() = PackageUtils.packageFromPendingIntent(getParcelableExtra<PendingIntent>(EXTRA_APP))

class PushRegisterService : LifecycleService() {
    private lateinit var database: GcmDatabase
    private var pendingStarts = 0

    override fun onCreate() {
        super.onCreate()
        database = GcmDatabase(this)
    }

    override fun onDestroy() {
        super.onDestroy()
        database.close()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val result = super.onStartCommand(intent, flags, startId)
        if (intent == null) return result
        ForegroundServiceContext.completeForegroundService(this, intent, TAG)
        pendingStarts++
        lifecycleScope.launchWhenStarted {
            try {
                handleIntent(intent)
            } finally {
                WakefulBroadcastReceiver.completeWakefulIntent(intent)
                if (--pendingStarts == 0) stopSelf()
            }
        }
        return result
    }

    private suspend fun request(
        packageName: String,
        extras: Bundle,
        delete: Boolean,
        requestId: String? = null
    ): Bundle {
        return try {
            if (!delete) ensureAppRegistrationAllowed(this, database, packageName)
            ensureCheckinIsUpToDate(this)
            val request = RegisterRequest()
                .build(this)
                .sender(extras.getString(EXTRA_SENDER))
                .checkin(LastCheckinInfo.read(this))
                .app(packageName)
                .delete(delete)
                .extraParams(extras)
            val result = completeRegisterRequest(this, database, request, requestId)
            if (result.containsKey(EXTRA_REGISTRATION_ID)) {
                Log.d(TAG, "Registration completed")
                TriggerReceiver.ensureConnected(this)
            }
            result
        } catch (e: Exception) {
            Log.w(TAG, "Failed to handle registration")
            Bundle().apply {
                putString(EXTRA_ERROR, PushRegisterManager.attachRequestId(ERROR_SERVICE_NOT_AVAILABLE, requestId))
            }
        }
    }

    private suspend fun handleIntent(intent: Intent) {
        val packageName = intent.appPackageName ?: return
        val delete = when (intent.action) {
            ACTION_C2DM_REGISTER -> intent.getStringExtra(EXTRA_DELETE) == "1"
            ACTION_C2DM_UNREGISTER -> true
            else -> return
        }
        val result = request(packageName, intent.extras ?: return, delete, intent.requestId)
        val reply = Intent(ACTION_C2DM_REGISTRATION).setPackage(packageName).putExtras(result)
        if (!sendReplyToMessenger(intent, reply)) sendOrderedBroadcast(reply, null)
    }

    private fun sendReplyToMessenger(intent: Intent, outIntent: Intent): Boolean {
        try {
            val messenger = intent.getParcelableExtra<Messenger>(EXTRA_MESSENGER) ?: return false
            val message = Message.obtain()
            message.obj = outIntent
            messenger.send(message)
            return true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to reply to messenger")
            return false
        }
    }

    override fun onBind(intent: Intent): IBinder? {
        Log.d(TAG, "onBind")
        super.onBind(intent)
        if (intent.action != ACTION_C2DM_REGISTER) return null
        return Messenger(PushRegisterHandler()).binder
    }

    private inner class PushRegisterHandler : Handler(Looper.getMainLooper()) {
        override fun sendMessageAtTime(msg: Message, uptimeMillis: Long): Boolean {
            // Messenger calls this on the Binder thread. Keep the UID on this request, including on API 19.
            msg.arg2 = Binder.getCallingUid()
            return super.sendMessageAtTime(msg, uptimeMillis)
        }

        override fun handleMessage(msg: Message) {
            val legacy = if (msg.what == 0) msg.obj as? Intent ?: return else null
            val packageName = if (legacy != null) legacy.appPackageName else msg.data.getString("pkg")
            if (packageName == null) return
            val service = this@PushRegisterService
            try {
                if (PackageUtils.getAndCheckPackage(service, packageName, msg.arg2) == null) return
            } catch (e: SecurityException) {
                Log.w(TAG, "Registration caller verification failed")
                return
            }
            if (legacy != null) {
                lifecycleScope.launchWhenStarted { handleIntent(legacy) }
                return
            }

            val replyTo = msg.replyTo ?: return
            val id = msg.arg1
            val what = msg.what
            fun reply(payload: Bundle) {
                val response = Message.obtain()
                response.what = what
                response.arg1 = id
                response.data = payload
                try {
                    replyTo.send(response)
                } catch (e: RemoteException) {
                    Log.w(TAG, "Failed to send registration reply")
                }
            }
            when (what) {
                1 -> {
                    val data = msg.data.getBundle("data") ?: return
                    lifecycleScope.launchWhenStarted {
                        val result = request(packageName, data, data.containsKey(EXTRA_DELETE))
                        reply(Bundle().apply { putBundle("data", result) })
                    }
                }
                2 -> {
                    val ack = Intent(service, McsService::class.java).setAction(McsConstants.ACTION_ACK)
                    ForegroundServiceContext(service).startService(ack)
                    reply(Bundle().apply { putBoolean("ack", true) })
                }
                else -> reply(Bundle().apply { putBoolean("unsupported", true) })
            }
        }
    }
}

class PushRegisterReceiver : WakefulBroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_IID_TOKEN_REQUEST || intent.appPackageName == null) return
        val request = Intent(context, PushRegisterService::class.java)
        request.action = if (intent.hasExtra(EXTRA_DELETE)) ACTION_C2DM_UNREGISTER else ACTION_C2DM_REGISTER
        request.putExtras(intent)
        startWakefulService(ForegroundServiceContext(context), request)
    }
}

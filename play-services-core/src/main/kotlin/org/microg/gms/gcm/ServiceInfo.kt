/*
 * SPDX-FileCopyrightText: 2020, microG Project Team
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.gcm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.Serializable

private const val ACTION_SERVICE_INFO_REQUEST = "org.microg.gms.gcm.SERVICE_INFO_REQUEST"
private const val ACTION_SERVICE_INFO_RESPONSE = "org.microg.gms.gcm.SERVICE_INFO_RESPONSE"
private const val EXTRA_SERVICE_INFO = "org.microg.gms.gcm.SERVICE_INFO"
private const val TAG = "GmsGcmStatusInfo"

data class ServiceInfo(val configuration: ServiceConfiguration, val connected: Boolean, val startTimestamp: Long, val learntMobileInterval: Int, val learntWifiInterval: Int, val learntOtherInterval: Int) : Serializable

data class ServiceConfiguration(val enabled: Boolean, val confirmNewApps: Boolean, val mobile: Int, val wifi: Int, val roaming: Int, val other: Int) : Serializable

private fun GcmPrefs.toConfiguration(): ServiceConfiguration = ServiceConfiguration(isEnabled, confirmNewApps, networkMobile, networkWifi, networkRoaming, networkOther)

class ServiceInfoReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        try {
            context.sendOrderedBroadcast(Intent(ACTION_SERVICE_INFO_RESPONSE).apply {
                setPackage(context.packageName)
                val prefs = GcmPrefs.get(context)
                val info = ServiceInfo(
                    configuration = prefs.toConfiguration(),
                    connected = McsService.isLoggedIn(context),
                    startTimestamp = McsService.getStartTimestamp(),
                    learntMobileInterval = prefs.learntMobileInterval,
                    learntWifiInterval = prefs.learntWifiInterval,
                    learntOtherInterval = prefs.learntOtherInterval
                )
                putExtra(EXTRA_SERVICE_INFO, info)
            }, null)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to send service info")
        }
    }
}

suspend fun getGcmServiceInfo(context: Context): ServiceInfo = withTimeout(5_000L) {
    val app = context.applicationContext
    val result = CompletableDeferred<ServiceInfo>()
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            try {
                result.complete(intent.getSerializableExtra(EXTRA_SERVICE_INFO) as ServiceInfo)
            } catch (e: RuntimeException) {
                result.completeExceptionally(e)
            }
        }
    }
    ContextCompat.registerReceiver(
        app, receiver, IntentFilter(ACTION_SERVICE_INFO_RESPONSE), ContextCompat.RECEIVER_NOT_EXPORTED
    )
    try {
        // The socket lives in :persistent. Only our own process can answer this request.
        app.sendBroadcast(Intent(ACTION_SERVICE_INFO_REQUEST, null, app, ServiceInfoReceiver::class.java))
        result.await()
    } finally {
        app.unregisterReceiver(receiver)
    }
}

suspend fun setGcmServiceConfiguration(context: Context, configuration: ServiceConfiguration) = withContext(Dispatchers.IO) {
    GcmPrefs.write(context, configuration)
}

/*
 * Copyright (C) 2013-2017 microG Project Team
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.gcm;

import android.app.ActivityManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.SystemClock;
import android.util.Log;

import androidx.core.app.PendingIntentCompat;
import androidx.legacy.content.WakefulBroadcastReceiver;

import org.microg.gms.checkin.CheckinPreferences;
import org.microg.gms.checkin.LastCheckinInfo;
import org.microg.gms.common.ForegroundServiceContext;

import static android.os.Build.VERSION.SDK_INT;
import static org.microg.gms.gcm.McsConstants.ACTION_CONNECT;
import static org.microg.gms.gcm.McsConstants.ACTION_HEARTBEAT;
import static org.microg.gms.gcm.McsConstants.ACTION_RECONNECT;

public class TriggerReceiver extends WakefulBroadcastReceiver {
    private static final String TAG = "GmsGcmTrigger";
    private static final String ACTION_ENSURE_CONNECTED = "org.microg.gms.gcm.ENSURE_CONNECTED";
    static final String MANUAL = "org.microg.gms.gcm.MANUAL";
    private static final String AVAILABLE = "org.microg.gms.gcm.AVAILABLE";
    private static boolean registered;

    private static synchronized void register(Context context) {
        if (SDK_INT >= 23 && !registered) {
            IntentFilter filter = new IntentFilter(android.os.PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED);
            if (SDK_INT >= 24) filter.addAction(ConnectivityManager.CONNECTIVITY_ACTION);
            context.getApplicationContext().registerReceiver(new TriggerReceiver(), filter);
            registered = true;
        }
    }

    // A dynamic receiver alone cannot wake a process killed while the device was offline at boot.
    static void awaitNetwork(Context context, boolean enable) {
        if (SDK_INT < 24) return;
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        Intent intent = new Intent(AVAILABLE, null, context, TriggerReceiver.class);
        PendingIntent callback = PendingIntentCompat.getBroadcast(context, 2, intent,
                enable ? 0 : PendingIntent.FLAG_NO_CREATE, false);
        if (callback == null) return;
        if (enable) {
            NetworkRequest request = new NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build();
            cm.registerNetworkCallback(request, callback);
        } else {
            cm.unregisterNetworkCallback(callback);
            callback.cancel();
        }
    }

    public static void ensureConnected(Context context) {
        context.sendBroadcast(new Intent(ACTION_ENSURE_CONNECTED, null, context, TriggerReceiver.class));
    }

    static boolean eligible(Context context, NetworkInfo network) {
        return network != null && network.isConnected() && CheckinPreferences.isEnabled(context)
                && GcmPrefs.get(context).isEnabledFor(network);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        GcmPrefs prefs = GcmPrefs.get(context);
        if (!prefs.isEnabled() || !CheckinPreferences.isEnabled(context)) {
            McsService.stop(context);
            return;
        }
        register(context);
        NetworkInfo network = cm.getActiveNetworkInfo();
        if (network == null || !network.isConnected() || !prefs.isEnabledFor(network)) {
            McsService.pause(context);
            if (!AVAILABLE.equals(action)) awaitNetwork(context, true);
            return;
        }
        awaitNetwork(context, false);
        long now = SystemClock.elapsedRealtime();
        boolean manual = MANUAL.equals(action);
        if (McsService.recovery.waiting(now)) {
            McsService.scheduleReconnect(context);
            return;
        }
        if (manual && !McsService.recovery.acceptManual(now)) return;
        LastCheckinInfo info = LastCheckinInfo.read(context);
        if (info.getAndroidId() == 0 || info.getSecurityToken() == 0) {
            context.sendBroadcast(new Intent(context, org.microg.gms.checkin.TriggerReceiver.class));
            return;
        }
        boolean heartbeat = ACTION_HEARTBEAT.equals(action) || ExtensionsKt.ACTION_GCM_RECONNECT.equals(action)
                || "android.provider.Telephony.SECRET_CODE".equals(action);
        if (SDK_INT >= 23 && android.os.PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED.equals(action)) {
            android.os.PowerManager power = (android.os.PowerManager) context.getSystemService(Context.POWER_SERVICE);
            if (power.isDeviceIdleMode()) return;
            heartbeat = true;
        }
        String command = manual ? ACTION_RECONNECT : heartbeat ? ACTION_HEARTBEAT : ACTION_CONNECT;
        try {
            if (startWakefulService(new ForegroundServiceContext(context),
                    new Intent(command, null, context, McsService.class)) != null) return;
        } catch (IllegalStateException | SecurityException e) {
            Log.w(TAG, "Background connection start denied");
        }
        if (SDK_INT >= 28 && context.getSystemService(ActivityManager.class).isBackgroundRestricted()) {
            ConnectionHealth.record(context, TransportEvent.BLOCKED);
        } else {
            ConnectionHealth.record(context, TransportEvent.CONNECT_FAILED);
            McsService.scheduleReconnect(context);
        }
    }

}

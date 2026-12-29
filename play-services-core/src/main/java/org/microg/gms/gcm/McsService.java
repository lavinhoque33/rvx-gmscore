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

import android.annotation.SuppressLint;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;
import android.content.pm.ResolveInfo;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Messenger;
import android.os.Parcelable;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserHandle;
import android.util.Base64;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;
import androidx.core.app.PendingIntentCompat;
import androidx.legacy.content.WakefulBroadcastReceiver;

import com.google.android.gms.BuildConfig;
import com.squareup.wire.Message;

import org.microg.gms.checkin.LastCheckinInfo;
import org.microg.gms.common.Constants;
import org.microg.gms.common.ForegroundServiceContext;
import org.microg.gms.common.ForegroundServiceInfo;
import org.microg.gms.common.PackageUtils;
import org.microg.gms.gcm.mcs.AppData;
import org.microg.gms.gcm.mcs.Close;
import org.microg.gms.gcm.mcs.DataMessageStanza;
import org.microg.gms.gcm.mcs.Extension;
import org.microg.gms.gcm.mcs.HeartbeatAck;
import org.microg.gms.gcm.mcs.HeartbeatPing;
import org.microg.gms.gcm.mcs.IqStanza;
import org.microg.gms.gcm.mcs.LoginRequest;
import org.microg.gms.gcm.mcs.LoginResponse;
import org.microg.gms.gcm.mcs.Setting;

import java.io.Closeable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;

import okio.ByteString;

import static android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP;
import static android.os.Build.VERSION.SDK_INT;
import static org.microg.gms.common.PackageUtils.warnIfNotPersistentProcess;
import static org.microg.gms.gcm.ExtensionsKt.ACTION_GCM_CONNECTED;
import static org.microg.gms.gcm.GcmConstants.*;
import static org.microg.gms.gcm.McsConstants.*;

@ForegroundServiceInfo(value = "Cloud messaging", resName = "service_name_mcs", resPackage = "com.google.android.gms")
public class McsService extends Service implements Handler.Callback {
    private static final String TAG = "GmsGcmMcsSvc";

    public static final String SELF_CATEGORY = "com.google.android.gsf.gtalkservice";
    public static final String IDLE_NOTIFICATION = "IdleNotification";
    public static final String FROM_FIELD = "gcm@android.com";

    public static final String SERVICE_HOST = "mtalk.google.com";
    // A few ports are available: 443, 5228-5230 but also 5222-5223
    // See https://github.com/microg/GmsCore/issues/408
    // Likely if the main port 5228 is blocked by a firewall, the other 52xx are blocked as well
    public static final int[] SERVICE_PORTS = {5228, 443};

    private static final int WAKELOCK_TIMEOUT = 5000;
    private static final int SOCKET_TIMEOUT = 15_000;
    private static final int MSG_RECONNECT = 43;
    static final RecoveryGate recovery = new RecoveryGate();
    private static volatile McsService current;
    private volatile long responseDeadline;
    private long lastIncomingNetworkRealtime;
    private long startTimestamp;
    private String activeNetworkPref;
    private Object activeNetwork;
    private boolean wasTornDown;
    private final AtomicInteger nextMessageId = new AtomicInteger(0x1000000);

    private volatile Socket sslSocket;
    private McsInputStream inputStream;
    private McsOutputStream outputStream;
    private Handler streamHandler;
    private PendingIntent heartbeatIntent;

    private final HandlerThread handlerThread = new HandlerThread("McsHandler");
    private Handler rootHandler;
    private volatile boolean loggedIn;

    private GcmDatabase database;

    private AlarmManager alarmManager;
    private PowerManager.WakeLock wakeLock;


    private static int maxTtl = 24 * 60 * 60;

    @Nullable
    private Method getUserIdMethod;
    @Nullable
    private Object deviceIdleController;
    @Nullable
    private Method addPowerSaveTempWhitelistAppMethod;
    @Nullable
    @RequiresApi(31)
    private Object powerExemptionManager;
    @Nullable
    @RequiresApi(31)
    private Method addToTemporaryAllowListMethod;

    private static void logd(Context context, String msg) {
        if (context == null || GcmPrefs.get(context).isGcmLogEnabled()) Log.d(TAG, msg);
    }

    @Override
    @SuppressLint("PrivateApi")
    public void onCreate() {
        super.onCreate();
        database = new GcmDatabase(this);
        heartbeatIntent = alarmIntent(this, ACTION_HEARTBEAT);
        alarmManager = (AlarmManager) getSystemService(ALARM_SERVICE);
        PowerManager powerManager = (PowerManager) getSystemService(POWER_SERVICE);
        wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mcs");
        wakeLock.setReferenceCounted(false);
        if (SDK_INT >= 23 && checkSelfPermission("android.permission.CHANGE_DEVICE_IDLE_TEMP_WHITELIST") == PackageManager.PERMISSION_GRANTED) {
            try {
                if (SDK_INT >= 31) {
                    Class<?> powerExemptionManagerClass = Class.forName("android.os.PowerExemptionManager");
                    powerExemptionManager = getSystemService(powerExemptionManagerClass);
                    addToTemporaryAllowListMethod =
                            powerExemptionManagerClass.getMethod("addToTemporaryAllowList", String.class, int.class, String.class, long.class);
                } else {
                    String deviceIdleControllerName = "deviceidle";
                    try {
                        Field field = Context.class.getField("DEVICE_IDLE_CONTROLLER");
                        deviceIdleControllerName = (String) field.get(null);
                    } catch (Exception ignored) {
                    }
                    IBinder binder = (IBinder) Class.forName("android.os.ServiceManager")
                            .getMethod("getService", String.class).invoke(null, deviceIdleControllerName);
                    if (binder != null) {
                        deviceIdleController = Class.forName("android.os.IDeviceIdleController$Stub")
                                .getMethod("asInterface", IBinder.class).invoke(null, binder);
                        getUserIdMethod = UserHandle.class.getMethod("getUserId", int.class);
                        addPowerSaveTempWhitelistAppMethod = deviceIdleController.getClass()
                                .getMethod("addPowerSaveTempWhitelistApp", String.class, long.class, int.class, String.class);
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "Power allowlist API is unavailable");
            }
        }
        // A restarted service must not dispatch through a handler bound to the old, closed database.
        handlerThread.start();
        rootHandler = new Handler(handlerThread.getLooper(), this);
        current = this;
    }

    public static void stop(Context context) {
        pause(context);
        TriggerReceiver.awaitNetwork(context, false);
    }

    static void pause(Context context) {
        AlarmManager alarms = (AlarmManager) context.getSystemService(ALARM_SERVICE);
        alarms.cancel(alarmIntent(context, ACTION_HEARTBEAT));
        alarms.cancel(alarmIntent(context, ACTION_RECONNECT));
        context.stopService(new Intent(context, McsService.class));
        ConnectionHealth.clearRestriction(context);
    }

    @Override
    public void onDestroy() {
        current = null;
        tryClose(sslSocket);
        rootHandler.removeCallbacksAndMessages(null);
        rootHandler.post(() -> {
            closeAll();
            database.close();
            handlerThread.quit();
        });
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    public static boolean isLoggedIn(Context context) {
        warnIfNotPersistentProcess(McsService.class);
        McsService service = current;
        return service != null && service.loggedIn && service.isConnected();
    }

    private boolean isConnected() {
        return inputStream != null && inputStream.isAlive() && outputStream != null && outputStream.isAlive()
                && !RecoveryGate.expired(responseDeadline, SystemClock.elapsedRealtime());
    }

    public static long getStartTimestamp() {
        McsService service = current;
        return service != null && service.loggedIn ? service.startTimestamp : 0;
    }

    private static PendingIntent alarmIntent(Context context, String action) {
        return PendingIntentCompat.getBroadcast(context, 1,
                new Intent(action, null, context, TriggerReceiver.class), 0, false);
    }

    private static void arm(AlarmManager alarms, long due, PendingIntent intent) {
        if (SDK_INT >= 23) {
            try {
                alarms.setExactAndAllowWhileIdle(ELAPSED_REALTIME_WAKEUP, due, intent);
            } catch (SecurityException denied) {
                alarms.setAndAllowWhileIdle(ELAPSED_REALTIME_WAKEUP, due, intent);
            }
        } else {
            alarms.setExact(ELAPSED_REALTIME_WAKEUP, due, intent);
        }
    }

    static void scheduleReconnect(Context context) {
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(CONNECTIVITY_SERVICE);
        if (!TriggerReceiver.eligible(context, cm.getActiveNetworkInfo())) {
            TriggerReceiver.ensureConnected(context);
            return;
        }
        AlarmManager alarms = (AlarmManager) context.getSystemService(ALARM_SERVICE);
        arm(alarms, recovery.retryAt(SystemClock.elapsedRealtime()), alarmIntent(context, ACTION_RECONNECT));
    }

    private void waitForResponse() {
        responseDeadline = SystemClock.elapsedRealtime() + RecoveryGate.RESPONSE_TIMEOUT;
        arm(alarmManager, responseDeadline, heartbeatIntent);
        rootHandler.sendEmptyMessageDelayed(MSG_HEARTBEAT, RecoveryGate.RESPONSE_TIMEOUT);
    }

    private void scheduleHeartbeat() {
        rootHandler.removeMessages(MSG_HEARTBEAT);
        responseDeadline = 0;
        int interval = GcmPrefs.get(this).getHeartbeatMsFor(activeNetworkPref);
        if (interval < 0) {
            TriggerReceiver.ensureConnected(this);
            return;
        }
        // An uninitialized automatic interval must never become a zero-delay alarm loop.
        if (interval == 0) interval = 5 * 60_000;
        arm(alarmManager, SystemClock.elapsedRealtime() + interval, heartbeatIntent);
    }


    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        ForegroundServiceContext.completeForegroundService(this, intent, TAG);
        if (intent == null) return START_REDELIVER_INTENT;
        wakeLock.acquire(WAKELOCK_TIMEOUT);
        if (ACTION_RECONNECT.equals(intent.getAction())) {
            rootHandler.sendEmptyMessage(MSG_RECONNECT);
        } else if (ACTION_CONNECT.equals(intent.getAction())) {
            rootHandler.sendEmptyMessage(MSG_CONNECT);
        } else if (ACTION_HEARTBEAT.equals(intent.getAction())) {
            rootHandler.sendEmptyMessage(MSG_HEARTBEAT);
        } else if (ACTION_SEND.equals(intent.getAction())) {
            handleSendMessage(intent);
        } else if (ACTION_ACK.equals(intent.getAction())) {
            rootHandler.sendEmptyMessage(MSG_ACK);
        }
        WakefulBroadcastReceiver.completeWakefulIntent(intent);
        return START_REDELIVER_INTENT;
    }

    private void handleSendMessage(Intent intent) {
        String messageId = intent.getStringExtra(EXTRA_MESSAGE_ID);
        String collapseKey = intent.getStringExtra(EXTRA_COLLAPSE_KEY);

        Messenger messenger = intent.getParcelableExtra(EXTRA_MESSENGER);
        intent.removeExtra(EXTRA_MESSENGER);

        Parcelable app = intent.getParcelableExtra(EXTRA_APP);
        String packageName = null;
        if (app instanceof PendingIntent) {
            packageName = PackageUtils.packageFromPendingIntent((PendingIntent) app);
        }
        if (packageName == null) {
            Log.w(TAG, "Failed to send message, missing package name");
            return;
        }
        if (packageName.equals(getPackageName()) && intent.hasExtra(EXTRA_APP_OVERRIDE)) {
            packageName = intent.getStringExtra(EXTRA_APP_OVERRIDE);
            intent.removeExtra(EXTRA_APP_OVERRIDE);
        }
        intent.removeExtra(EXTRA_APP);

        int ttl;
        try {
            if (intent.hasExtra(EXTRA_TTL)) {
                ttl = Integer.parseInt(intent.getStringExtra(EXTRA_TTL));
                if (ttl < 0 || ttl > maxTtl) {
                    ttl = maxTtl;
                }
            } else {
                ttl = maxTtl;
            }
        } catch (NumberFormatException e) {
            Log.w(TAG, "Invalid message TTL, using maximum");
            ttl = maxTtl;
        }

        String to = intent.getStringExtra(EXTRA_SEND_TO);
        if (to == null) {
            // TODO: error missing_to
            Log.w(TAG, "missing to");
            return;
        }

        String from = intent.getStringExtra(EXTRA_SEND_FROM);
        if (from != null) {
            intent.removeExtra(EXTRA_SEND_FROM);
        } else {
            from = intent.getStringExtra(EXTRA_FROM);
        }
        if (from == null) {
            GcmDatabase.Registration reg = database.getRegistration(packageName, PackageUtils.firstSignatureDigest(this, packageName));
            if (reg != null) from = reg.registerId;
        }
        if (from == null) {
            Log.e(TAG, "Can't send message, missing from!");
            return;
        }

        String registrationId = intent.getStringExtra(EXTRA_REGISTRATION_ID);
        intent.removeExtra(EXTRA_REGISTRATION_ID);

        List<AppData> appData = new ArrayList<>();
        Bundle extras = intent.getExtras();
        for (String key : extras.keySet()) {
            if (!key.startsWith("google.")) {
                Object val = extras.get(key);
                if (val instanceof String) {
                    appData.add(new AppData.Builder().key(key).value_((String) val).build());
                }
            }
        }

        byte[] rawDataArray = intent.getByteArrayExtra("rawData");
        ByteString rawData = rawDataArray != null ? ByteString.of(rawDataArray) : null;

        try {
            DataMessageStanza msg = new DataMessageStanza.Builder()
                    .sent(System.currentTimeMillis() / 1000L)
                    .id(Integer.toHexString(nextMessageId.incrementAndGet()))
                    .persistent_id(messageId)
                    .token(collapseKey)
                    .from(from)
                    .reg_id(registrationId)
                    .to(to)
                    .category(packageName)
                    .raw_data(rawData)
                    .ttl(ttl)
                    .app_data(appData).build();

            send(MCS_DATA_MESSAGE_STANZA_TAG, msg);
            if (messenger != null) {
                messenger.send(android.os.Message.obtain());
            }
            database.noteAppMessage(packageName, DataMessageStanza.ADAPTER.encodedSize(msg));
        } catch (Exception e) {
            Log.w(TAG, "Failed to send upstream message");
        }
    }

    private void startHandshake(SSLSocket sslSocket) throws Exception {
        if (SDK_INT >= 24) {
            SSLParameters params = sslSocket.getSSLParameters();
            params.setEndpointIdentificationAlgorithm("HTTPS");
            sslSocket.setSSLParameters(params);
        }
        sslSocket.startHandshake();
        if (SDK_INT < 24) {
            if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(SERVICE_HOST, sslSocket.getSession())) {
                throw new SSLException("Hostname verification failed for " + SERVICE_HOST);
            }
        }
    }

    private void connect(int port) throws Exception {
        this.wasTornDown = false;

        logd(this, "Starting MCS connection to port " + port + "...");
        Socket socket = new Socket();
        sslSocket = socket;
        socket.connect(new InetSocketAddress(SERVICE_HOST, port), SOCKET_TIMEOUT);
        logd(this, "Connected to MCS port " + port);
        sslSocket = SSLContext.getDefault().getSocketFactory().createSocket(socket, SERVICE_HOST, port, true);
        sslSocket.setSoTimeout(SOCKET_TIMEOUT);
        startHandshake((SSLSocket) sslSocket);
        sslSocket.setSoTimeout(0);
        if (current != this) {
            closeAll();
            return;
        }
        // Late stream callbacks must never tear down a replacement socket.
        streamHandler = new Handler(handlerThread.getLooper(), message -> {
            if (message.getTarget() != streamHandler || current != this) return true;
            return handleMessage(message);
        });
        inputStream = new McsInputStream(sslSocket.getInputStream(), streamHandler);
        outputStream = new McsOutputStream(sslSocket.getOutputStream(), streamHandler);
        inputStream.start();
        outputStream.start();
        startTimestamp = System.currentTimeMillis();
        lastIncomingNetworkRealtime = SystemClock.elapsedRealtime();
        waitForResponse();
    }

    private void maintain(int command) {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        NetworkInfo info = cm.getActiveNetworkInfo();
        if (!TriggerReceiver.eligible(this, info)) {
            closeAll();
            TriggerReceiver.ensureConnected(this);
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (recovery.waiting(now)) return;
        String pref = GcmPrefs.get(this).getNetworkPrefForInfo(info);
        Object network = SDK_INT >= 23 ? cm.getActiveNetwork() : info.getType();
        boolean changed = !pref.equals(activeNetworkPref) || !java.util.Objects.equals(network, activeNetwork);
        if (changed && streamHandler != null) ConnectionHealth.record(this, TransportEvent.SWITCHED);
        if (!changed && command != MSG_RECONNECT && streamHandler != null) {
            if (RecoveryGate.expired(responseDeadline, now)) {
                if (loggedIn) GcmPrefs.get(this).learnTimeout(this, activeNetworkPref);
                ConnectionHealth.record(this, TransportEvent.TIMEOUT);
                handleTeardown();
            } else if (!isConnected()) {
                ConnectionHealth.record(this, TransportEvent.IO_FAILED);
                handleTeardown();
            } else if (command == MSG_HEARTBEAT && responseDeadline == 0) {
                HeartbeatPing.Builder ping = new HeartbeatPing.Builder();
                if (inputStream.newStreamIdAvailable()) ping.last_stream_id_received(inputStream.getStreamId());
                send(MCS_HEARTBEAT_PING_TAG, ping.build());
                waitForResponse();
            }
            return;
        }
        closeAll();
        activeNetworkPref = pref;
        activeNetwork = network;
        alarmManager.cancel(alarmIntent(this, ACTION_RECONNECT));
        for (int port : SERVICE_PORTS) {
            if (current != this) return;
            if (!TriggerReceiver.eligible(this, cm.getActiveNetworkInfo())) {
                TriggerReceiver.ensureConnected(this);
                return;
            }
            try {
                connect(port);
                return;
            } catch (Exception e) {
                Log.w(TAG, "Failed to connect to MCS port " + port);
                closeAll();
            }
        }

        ConnectionHealth.record(this, TransportEvent.CONNECT_FAILED);
        handleTeardown();
    }

    private void handleClose(Close close) {
        Log.w(TAG, "MCS server requested close");
        throw new RuntimeException("Server requested close!");
    }

    private void handleLoginResponse(LoginResponse loginResponse) {
        if (loginResponse.error == null) {
            GcmPrefs.clearLastPersistedId(this);
            loggedIn = true;
            scheduleHeartbeat();
            ConnectionHealth.record(this, TransportEvent.CONNECTED);
            Log.i(TAG, "MCS login accepted");
            notifyGcmConnected();
            wakeLock.release();
        } else {
            ConnectionHealth.record(this, TransportEvent.LOGIN_FAILED);
            Log.w(TAG, "MCS login rejected");
            throw new RuntimeException("Could not login");
        }
    }

    private void notifyGcmConnected() {
        Intent intent = new Intent(ACTION_GCM_CONNECTED);
        intent.setPackage(BuildConfig.APPLICATION_ID);
        sendBroadcast(intent);
    }

    private void handleCloudMessage(DataMessageStanza message) {
        if (message.persistent_id != null) {
            GcmPrefs.get(this).extendLastPersistedId(this, message.persistent_id);
        }
        if (SELF_CATEGORY.equals(message.category)) {
            handleSelfMessage(message);
        } else {
            ConnectionHealth.record(this, TransportEvent.RECEIVED, message.category);
            try {
                handleAppMessage(message);
            } catch (RuntimeException e) {
                ConnectionHealth.record(this, TransportEvent.SEND_FAILED, message.category);
                Log.w(TAG, "Downstream dispatch failed");
            }
        }
    }

    private void handleHeartbeatPing(HeartbeatPing ping) {
        HeartbeatAck.Builder ack = new HeartbeatAck.Builder().status(ping.status);
        if (inputStream.newStreamIdAvailable()) {
            ack.last_stream_id_received(inputStream.getStreamId());
        }
        send(MCS_HEARTBEAT_ACK_TAG, ack.build());
    }

    private void handleHeartbeatAck(HeartbeatAck ack) {
        if (!loggedIn || responseDeadline == 0) return;
        GcmPrefs.get(this).learnReached(this, activeNetworkPref,
                SystemClock.elapsedRealtime() - lastIncomingNetworkRealtime);
        scheduleHeartbeat();
        wakeLock.release();
    }

    private LoginRequest buildLoginRequest() {
        LastCheckinInfo info = LastCheckinInfo.read(this);
        return new LoginRequest.Builder()
                .adaptive_heartbeat(false)
                .auth_service(LoginRequest.AuthService.ANDROID_ID)
                .auth_token(Long.toString(info.getSecurityToken()))
                .id("android-" + SDK_INT)
                .domain("mcs.android.com")
                .device_id("android-" + Long.toHexString(info.getAndroidId()))
                .network_type(1)
                .resource(Long.toString(info.getAndroidId()))
                .user(Long.toString(info.getAndroidId()))
                .use_rmq2(true)
                .setting(Collections.singletonList(new Setting.Builder().name("new_vc").value_("1").build()))
                .received_persistent_id(GcmPrefs.get(this).getLastPersistedIds())
                .build();
    }

    private void handleAppMessage(DataMessageStanza msg) {
        // Internal registrations use Google's server identity, not the package of a co-installed broker.
        String category = msg.category;
        String packageName = Constants.GMS_PACKAGE_NAME.equals(category) ? getPackageName() : category;
        GcmDatabase.App app = category == null || category.isEmpty() ? null : database.getApp(category);
        if (app == null || !app.allowRegister) {
            logd(this, "Downstream: missing or blocked registration");
            ConnectionHealth.record(this, TransportEvent.NOT_ALLOWED, category);
            return;
        }

        try {
            if (!getPackageManager().getApplicationInfo(packageName, 0).enabled) {
                logd(this, "Downstream: disabled app");
                ConnectionHealth.record(this, TransportEvent.UNAVAILABLE, category);
                return;
            }
        } catch (PackageManager.NameNotFoundException e) {
            logd(this, "Downstream: missing app");
            ConnectionHealth.record(this, TransportEvent.UNAVAILABLE, category);
            return;
        }

        Intent intent = new Intent();
        intent.setAction(ACTION_C2DM_RECEIVE);
        intent.putExtra(EXTRA_FROM, msg.from);
        intent.putExtra(EXTRA_MESSAGE_ID, msg.id);
        if (msg.sent != null && msg.sent != 0) intent.putExtra(EXTRA_SENT_TIME, msg.sent);
        if (msg.ttl != null && msg.ttl != 0) intent.putExtra(EXTRA_TTL, msg.ttl);
        if (msg.persistent_id != null) intent.putExtra(EXTRA_MESSAGE_ID, msg.persistent_id);
        if (msg.token != null) intent.putExtra(EXTRA_COLLAPSE_KEY, msg.token);
        if (msg.raw_data != null) {
            intent.putExtra(EXTRA_RAWDATA_BASE64, Base64.encodeToString(msg.raw_data.toByteArray(), Base64.DEFAULT));
            intent.putExtra(EXTRA_RAWDATA, msg.raw_data.toByteArray());
        }
        if (app.wakeForDelivery) {
            intent.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
        } else {
            intent.addFlags(Intent.FLAG_EXCLUDE_STOPPED_PACKAGES);
        }
        for (AppData appData : msg.app_data) {
            if (appData.key == null) continue;
            String key = appData.key.toLowerCase(Locale.US);
            // Some keys are exclusively set by the client and not the app.
            if (key.equals(EXTRA_FROM) || (key.startsWith("google.") && !key.startsWith("google.c."))) continue;
            intent.putExtra(appData.key, appData.value_);
        }

        String receiverPermission = null;
        try {
            String name = packageName + ".permission.C2D_MESSAGE";
            PermissionInfo info = getPackageManager().getPermissionInfo(name, 0);
            if (info.packageName.equals(packageName)) {
                receiverPermission = name;
            }
        } catch (Exception ignored) {
            // Keep null, no valid permission found
        }

        boolean targeted = dispatchMessage(intent, packageName, receiverPermission, app.wakeForDelivery);
        // A package-scoped implicit broadcast also reaches runtime-only receivers.
        TransportEvent event = targeted || receiverPermission == null
                ? TransportEvent.DISPATCHED : TransportEvent.NO_ROUTE;
        ConnectionHealth.record(this, event, category);
        if (targeted) {
            database.noteAppMessage(category, DataMessageStanza.ADAPTER.encodedSize(msg));
            logd(this, "Downstream: dispatch attempted");
        }
    }

    private boolean dispatchMessage(Intent intent, String packageName, @Nullable String permission, boolean wake) {
        if (permission == null) intent.setPackage(packageName);

        PackageManager pm = getPackageManager();
        List<ResolveInfo> receivers = pm.queryBroadcastReceivers(intent, PackageManager.GET_RESOLVED_FILTER);
        boolean targeted = false;
        if (receivers != null) {
            for (ResolveInfo receiver : receivers) {
                ActivityInfo info = receiver.activityInfo;
                if (info == null || !canSendTo(info)) continue;

                boolean own = packageName.equals(info.packageName);
                boolean matchingCategory = !own && receiver.filter != null && receiver.filter.hasCategory(packageName);
                boolean authorized = matchingCategory && permission != null
                        && pm.checkPermission(permission, info.packageName) == PackageManager.PERMISSION_GRANTED;
                Route route = Route.select(own, permission != null, matchingCategory, authorized);
                if (route == Route.NONE) continue;

                if (route == Route.IMPLICIT) {
                    targeted = true;
                    break;
                }

                Intent explicit = new Intent(intent);
                explicit.setComponent(new ComponentName(info.packageName, info.name));
                if (route == Route.OWN && wake) addPowerSaveTempWhitelistApp(packageName);
                sendOrderedBroadcast(explicit, route == Route.OWN ? null : permission);
                targeted = true;
            }
        }

        if (permission == null) {
            // PackageManager cannot see runtime receivers. Keep the package-scoped broadcast even without a match.
            if (wake) addPowerSaveTempWhitelistApp(packageName);
            sendOrderedBroadcast(intent, null);
        }

        if (!targeted) {
            logd(this, permission == null ? "Downstream: implicit attempt, no resolved target"
                    : "Downstream: no eligible receiver");
        }
        return targeted;
    }

    enum Route {
        NONE, IMPLICIT, OWN, THIRD_PARTY;

        static Route select(boolean own, boolean protectedMessage, boolean matchingCategory, boolean authorized) {
            if (!protectedMessage) return own ? IMPLICIT : NONE;
            if (own) return OWN;
            return matchingCategory && authorized ? THIRD_PARTY : NONE;
        }
    }

    private boolean canSendTo(ActivityInfo receiver) {
        if (receiver.applicationInfo.uid == getApplicationInfo().uid) return true;

        return receiver.exported && (receiver.permission == null
                || checkPermission(receiver.permission, android.os.Process.myPid(), android.os.Process.myUid())
                == PackageManager.PERMISSION_GRANTED);
    }

    private void addPowerSaveTempWhitelistApp(String packageName) {
        if (SDK_INT >= 31) {
            try {
                if (addToTemporaryAllowListMethod != null && powerExemptionManager != null) {
                    logd(this, "Adding app to the temp allowlist");
                    addToTemporaryAllowListMethod.invoke(powerExemptionManager, packageName, 0, "GCM Push", 10000);
                }
            } catch (Exception e) {
                Log.e(TAG, "Error adding app to the temp allowlist");
            }
        } else if (SDK_INT >= 23) {
            try {
                if (getUserIdMethod != null && addPowerSaveTempWhitelistAppMethod != null && deviceIdleController != null) {
                    int userId = (int) getUserIdMethod.invoke(null, getPackageManager().getApplicationInfo(packageName, 0).uid);
                    logd(this, "Adding app to the temp whitelist");
                    addPowerSaveTempWhitelistAppMethod.invoke(deviceIdleController, packageName, 10000, userId, "GCM Push");
                }
            } catch (Exception e) {
                Log.w(TAG, "Error adding app to the temp whitelist");
            }
        }
    }

    private void handleSelfMessage(DataMessageStanza msg) {
        for (AppData appData : msg.app_data) {
            if (IDLE_NOTIFICATION.equals(appData.key)) {
                DataMessageStanza.Builder msgResponse = new DataMessageStanza.Builder()
                        .id(Integer.toHexString(nextMessageId.incrementAndGet()))
                        .from(FROM_FIELD)
                        .sent(System.currentTimeMillis() / 1000)
                        .ttl(0)
                        .category(SELF_CATEGORY)
                        .app_data(Collections.singletonList(new AppData.Builder().key(IDLE_NOTIFICATION).value_("false").build()));
                if (inputStream.newStreamIdAvailable()) {
                    msgResponse.last_stream_id_received(inputStream.getStreamId());
                }
                send(MCS_DATA_MESSAGE_STANZA_TAG, msgResponse.build());
            }
        }
    }

    private void send(int type, Message message) {
        rootHandler.sendMessage(rootHandler.obtainMessage(MSG_OUTPUT, type, 0, message));
    }

    private void sendOutputStream(int what, int arg, Object obj) {
        McsOutputStream os = outputStream;
        if (os != null && os.isAlive()) {
            Handler outputHandler = os.getHandler();
            if (outputHandler != null)
                outputHandler.sendMessage(outputHandler.obtainMessage(what, arg, 0, obj));
        }
    }

    @Override
    public boolean handleMessage(android.os.Message msg) {
        if (current != this) return true;
        switch (msg.what) {
            case MSG_INPUT:
                handleInput(msg.arg1, (Message) msg.obj);
                return true;
            case MSG_OUTPUT:
                sendOutputStream(MSG_OUTPUT, msg.arg1, msg.obj);
                return true;
            case MSG_INPUT_ERROR:
            case MSG_OUTPUT_ERROR:
                logd(this, "MCS I/O error");
                if (msg.obj instanceof SocketException) {
                    SocketException e = (SocketException) msg.obj;
                    if ("Connection reset".equals(e.getMessage())) {
                        GcmPrefs.get(this).learnTimeout(this, activeNetworkPref);
                    }
                }
            case MSG_TEARDOWN:
                ConnectionHealth.record(this, TransportEvent.IO_FAILED);
                handleTeardown();
                return true;
            case MSG_CONNECT:
            case MSG_RECONNECT:
            case MSG_HEARTBEAT:
                maintain(msg.what);
                return true;
            case MSG_ACK:
                logd(this, "Ack initiated");
                if (isConnected()) {
                    IqStanza.Builder iq = new IqStanza.Builder()
                            .type(IqStanza.IqType.SET)
                            .id("")
                            .extension(new Extension.Builder().id(13).data_(ByteString.EMPTY).build()) // StreamAck
                            .status(0L);
                    if (inputStream.newStreamIdAvailable()) {
                        iq.last_stream_id_received(inputStream.getStreamId());
                    }
                    send(MCS_IQ_STANZA_TAG, iq.build());
                } else {
                    logd(this, "Ignoring ack, not connected!");
                }
                return true;
            case MSG_OUTPUT_READY:
                logd(this, "Sending login request...");
                send(MCS_LOGIN_REQUEST_TAG, buildLoginRequest());
                return true;
            case MSG_OUTPUT_DONE:
                handleOutputDone(msg);
                return true;
        }
        Log.w(TAG, "Unknown handler message");
        return false;
    }

    private void handleOutputDone(android.os.Message msg) {
        switch (msg.arg1) {
            case MCS_HEARTBEAT_PING_TAG:
                wakeLock.release();
                break;
            default:
        }
    }

    private void handleInput(int type, Message message) {
        try {
            switch (type) {
                case MCS_DATA_MESSAGE_STANZA_TAG:
                    handleCloudMessage((DataMessageStanza) message);
                    break;
                case MCS_HEARTBEAT_PING_TAG:
                    handleHeartbeatPing((HeartbeatPing) message);
                    break;
                case MCS_HEARTBEAT_ACK_TAG:
                    handleHeartbeatAck((HeartbeatAck) message);
                    break;
                case MCS_CLOSE_TAG:
                    handleClose((Close) message);
                    break;
                case MCS_LOGIN_RESPONSE_TAG:
                    handleLoginResponse((LoginResponse) message);
                    break;
                default:
                    Log.w(TAG, "Unknown MCS message type");
            }
            if (loggedIn) recovery.recovered();
            lastIncomingNetworkRealtime = SystemClock.elapsedRealtime();
        } catch (Exception e) {
            Log.w(TAG, "Exception when handling MCS input");
            if (type != MCS_LOGIN_RESPONSE_TAG) ConnectionHealth.record(this, TransportEvent.IO_FAILED);
            handleTeardown();
        }
    }

    private static void tryClose(Closeable closeable) {
        if (closeable != null) {
            try {
                closeable.close();
            } catch (Exception ignored) {
            }
        }
    }

    private void closeAll() {
        if (loggedIn) ConnectionHealth.record(this, TransportEvent.DISCONNECTED);
        loggedIn = false;
        responseDeadline = 0;
        streamHandler = null;
        rootHandler.removeMessages(MSG_HEARTBEAT);
        rootHandler.removeMessages(MSG_OUTPUT);
        if (current == this) alarmManager.cancel(heartbeatIntent);
        tryClose(inputStream);
        tryClose(outputStream);
        tryClose(sslSocket);
        sslSocket = null;
    }

    private void handleTeardown() {
        if (wasTornDown || current != this) return;
        wasTornDown = true;
        closeAll();
        scheduleReconnect(this);
        if (wakeLock != null) {
            try {
                wakeLock.release();
            } catch (Exception ignored) {
            }
        }
    }
}

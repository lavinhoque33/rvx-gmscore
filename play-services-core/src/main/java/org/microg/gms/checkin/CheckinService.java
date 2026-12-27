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

package org.microg.gms.checkin;

import android.accounts.Account;
import android.accounts.AccountManager;
import android.app.Activity;
import android.app.AlarmManager;
import android.app.IntentService;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.IBinder;
import android.os.RemoteException;
import android.os.ResultReceiver;
import android.util.Log;

import androidx.core.app.PendingIntentCompat;
import androidx.legacy.content.WakefulBroadcastReceiver;

import com.google.android.gms.checkin.internal.ICheckinService;

import org.microg.gms.auth.AuthConstants;
import org.microg.gms.common.ForegroundServiceInfo;
import org.microg.gms.common.ForegroundServiceContext;
import org.microg.gms.people.PeopleManager;

@ForegroundServiceInfo(value = "Google device registration", resName = "service_name_checkin", resPackage = "com.google.android.gms")
public class CheckinService extends IntentService {
    private static final String TAG = "GmsCheckinSvc";
    public static final long MAX_VALID_CHECKIN_AGE = 24 * 60 * 60 * 1000; // 24 hours
    public static final long REGULAR_CHECKIN_INTERVAL = 12 * 60 * 60 * 1000; // 12 hours
    public static final long BACKUP_CHECKIN_DELAY = 3 * 60 * 60 * 1000; // 3 hours
    public static final String BIND_ACTION = "com.google.android.gms.checkin.BIND_TO_SERVICE";
    public static final String EXTRA_FORCE_CHECKIN = "force";
    public static final String EXTRA_RESULT_RECEIVER = "receiver";
    public static final String EXTRA_NEW_CHECKIN_TIME = "checkin_time";

    private ICheckinService iface = new ICheckinService.Stub() {
        @Override
        public String getDeviceDataVersionInfo() throws RemoteException {
            return LastCheckinInfo.read(CheckinService.this).getDeviceDataVersionInfo();
        }

        @Override
        public long getLastCheckinSuccessTime() throws RemoteException {
            return LastCheckinInfo.read(CheckinService.this).getLastCheckin();
        }

        @Override
        public String getLastSimOperator() throws RemoteException {
            return null;
        }
    };

    public CheckinService() {
        super(TAG);
    }

    @SuppressWarnings("MissingPermission")
    @Override
    protected void onHandleIntent(Intent intent) {
        if (intent == null) return;
        try {
            ResultReceiver receiver = intent.getParcelableExtra(EXTRA_RESULT_RECEIVER);
            boolean refreshed = false;
            long successTime = 0;
            try {
                ForegroundServiceContext.completeForegroundService(this, intent, TAG);
                if (CheckinPreferences.isEnabled(this)) {
                    boolean force = intent.getBooleanExtra(EXTRA_FORCE_CHECKIN, false);
                    refreshed = CheckinManager.checkin(this, force) != null;
                    LastCheckinInfo current = LastCheckinInfo.read(this);
                    if (CheckinPreferences.isEnabled(this) && CheckinState.isUsable(current)) {
                        successTime = current.getLastCheckin();
                    }
                }
            } finally {
                if (receiver != null) {
                    Bundle result = new Bundle();
                    result.putLong(EXTRA_NEW_CHECKIN_TIME, successTime);
                    receiver.send(successTime > 0 ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
                }
            }

            if (refreshed && successTime > 0) {
                String accountType = AuthConstants.DEFAULT_ACCOUNT_TYPE;
                for (Account account : AccountManager.get(this).getAccountsByType(accountType)) {
                    PeopleManager.loadUserInfo(this, account);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Check-in failed");
        } finally {
            WakefulBroadcastReceiver.completeWakefulIntent(intent);
            schedule(this);
            // IntentService stops by start ID after the last queued request.
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        String action = intent.getAction();
        if (BIND_ACTION.equals(action) || (getPackageName() + ".checkin.BIND_TO_SERVICE").equals(action)) {
            return iface.asBinder();
        } else {
            return super.onBind(intent);
        }
    }

    static void schedule(Context context) {
        AlarmManager alarmManager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        PendingIntent pendingIntent = PendingIntentCompat.getBroadcast(context,
                TriggerReceiver.class.getName().hashCode(), new Intent(context, TriggerReceiver.class),
                PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_UPDATE_CURRENT, false);
        long next = LastCheckinInfo.read(context).getLastCheckin() + REGULAR_CHECKIN_INTERVAL;
        alarmManager.set(AlarmManager.RTC, Math.max(next, System.currentTimeMillis() + BACKUP_CHECKIN_DELAY),
                pendingIntent);
    }
}

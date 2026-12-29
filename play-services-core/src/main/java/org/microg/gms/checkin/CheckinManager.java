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
import android.content.ContentResolver;
import android.content.Context;
import android.util.Log;

import org.microg.gms.auth.AuthConstants;
import org.microg.gms.auth.AuthRequest;
import org.microg.gms.common.Constants;
import org.microg.gms.common.DeviceConfiguration;
import org.microg.gms.common.Utils;
import org.microg.gms.gcm.ConnectionHealth;
import org.microg.gms.gcm.TransportEvent;
import org.microg.gms.gservices.GServices;
import org.microg.gms.settings.SettingsContract;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

public class CheckinManager {
    private static final long MIN_CHECKIN_INTERVAL = 3 * 60 * 60 * 1000; // 3 hours

    @SuppressWarnings("MissingPermission")
    public static synchronized LastCheckinInfo checkin(Context context, boolean force) throws IOException {
        LastCheckinInfo info = LastCheckinInfo.read(context);
        if (!force && info.getAndroidId() != 0 && info.getSecurityToken() != 0
                && info.getLastCheckin() > System.currentTimeMillis() - MIN_CHECKIN_INTERVAL)
            return null;
        if (!CheckinPreferences.isEnabled(context))
            return null;
        try {
            LastCheckinInfo result = requestCheckin(context, info);
            if (result != null) ConnectionHealth.record(context, TransportEvent.CHECKED_IN);
            return result;
        } catch (IOException | RuntimeException e) {
            ConnectionHealth.record(context, TransportEvent.CHECKIN_FAILED);
            throw e;
        }
    }

    @SuppressWarnings("MissingPermission")
    private static LastCheckinInfo requestCheckin(Context context, LastCheckinInfo info) throws IOException {
        List<CheckinClient.Account> accounts = new ArrayList<CheckinClient.Account>();
        AccountManager accountManager = AccountManager.get(context);
        String accountType = AuthConstants.DEFAULT_ACCOUNT_TYPE;
        for (Account account : accountManager.getAccountsByType(accountType)) {
            String token = null;
            try{
                token = new AuthRequest()
                        .email(account.name).token(accountManager.getPassword(account))
                        .hasPermission(true).service("ac2dm")
                        .app("com.google.android.gsf", Constants.GMS_PACKAGE_SIGNATURE_SHA1)
                        .getResponse(5000).LSid;
            } catch (Exception e) {
                Log.i("CheckinManager", "Could not get an account token for check-in");
            }
            accounts.add(new CheckinClient.Account(account.name, token));
        }
        CheckinRequest request = CheckinClient.makeRequest(context,
                new DeviceConfiguration(context), Utils.getDeviceIdentifier(context),
                Utils.getPhoneInfo(context), info, Utils.getLocale(context), accounts);
        return handleResponse(context, CheckinClient.request(request));
    }

    private static LastCheckinInfo createLastCheckinInfo(CheckinResponse r) {
        return new LastCheckinInfo(
                r.timeMs != null ? r.timeMs : 0L,
                r.androidId != null ? r.androidId: 0L,
                r.securityToken != null ? r.securityToken : 0L,
                r.digest != null ? r.digest: SettingsContract.CheckIn.INITIAL_DIGEST,
                r.versionInfo != null ? r.versionInfo : "",
                r.deviceDataVersionInfo != null ? r.deviceDataVersionInfo : ""
        );
    }

    private static LastCheckinInfo handleResponse(Context context, CheckinResponse response) throws IOException {
        LastCheckinInfo info = createLastCheckinInfo(response);
        if (info.getAndroidId() == 0 || info.getSecurityToken() == 0 || info.getLastCheckin() <= 0) {
            throw new IOException("Incomplete device check-in");
        }
        if (!CheckinPreferences.isEnabled(context)) return null;
        info.write(context);
        // Login also checks in directly, without going through CheckinService.
        org.microg.gms.gcm.TriggerReceiver.ensureConnected(context);

        ContentResolver resolver = context.getContentResolver();
        for (CheckinResponse.GservicesSetting setting : response.setting) {
            GServices.setString(resolver, setting.name.utf8(), setting.value_.utf8());
        }

        return info;
    }
}

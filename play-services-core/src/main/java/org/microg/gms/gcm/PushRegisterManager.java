/*
 * Copyright (C) 2018 microG Project Team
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

import android.content.Context;
import android.os.Bundle;
import android.util.Log;

import org.microg.gms.checkin.CheckinPreferences;
import org.microg.gms.checkin.CheckinState;
import org.microg.gms.checkin.LastCheckinInfo;
import org.microg.gms.utils.ExtendedPackageInfo;

import java.io.IOException;

import static org.microg.gms.gcm.GcmConstants.ERROR_SERVICE_NOT_AVAILABLE;
import static org.microg.gms.gcm.GcmConstants.EXTRA_ERROR;
import static org.microg.gms.gcm.GcmConstants.EXTRA_REGISTRATION_ID;
import static org.microg.gms.gcm.GcmConstants.EXTRA_RETRY_AFTER;
import static org.microg.gms.gcm.GcmConstants.EXTRA_UNREGISTERED;

public class PushRegisterManager {
    private static final String TAG = "GmsGcmRegisterMgr";

    public static RegisterResponse unregister(Context context, String packageName, String pkgSignature, String sender, String info) {
        GcmDatabase database = new GcmDatabase(context);
        RegisterResponse response = new RegisterResponse();
        try {
            response = new RegisterRequest()
                    .build(context)
                    .sender(sender)
                    .info(info)
                    .checkin(LastCheckinInfo.read(context))
                    .app(packageName, pkgSignature)
                    .delete(true)
                    .getResponse();
        } catch (IOException e) {
            Log.w(TAG, "Unregister request failed");
        }
        if (!packageName.equals(response.deleted)) {
            database.noteAppRegistrationError(packageName, response.responseText);
        } else {
            database.noteAppUnregistered(packageName, pkgSignature);
        }
        database.close();
        return response;
    }

    public static Bundle completeRegisterRequest(Context context, GcmDatabase database,
                                                 String requestId, RegisterRequest request) {
        try {
            prepare(context, request, request.app);
            if (request.delete && database.getRegistration(request.app, request.appSignature) == null) {
                Bundle result = new Bundle();
                result.putString(EXTRA_UNREGISTERED, attachRequestId(request.app, requestId));
                return result;
            }

            RegisterResponse response = request.delete
                    ? request.getResponse()
                    : RegisterResponse.register(request.app, request.sender,
                            cleanup -> sendRegistration(context, database, request, cleanup));
            Bundle result = handleResponse(database, request, response, requestId);
            if (!request.delete) {
                boolean throttled = response.status == 429 || response.status == 503
                        || result.getLong(EXTRA_RETRY_AFTER, 0) > 0;
                TransportEvent event = result.containsKey(EXTRA_REGISTRATION_ID) ? TransportEvent.REGISTERED
                        : throttled ? TransportEvent.THROTTLED : TransportEvent.REGISTER_FAILED;
                ConnectionHealth.record(context, event, request.app);
            }
            return result;
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Registration request failed");
            if (!request.delete) ConnectionHealth.record(context, TransportEvent.REGISTER_FAILED, request.app);
            Bundle result = new Bundle();
            result.putString(EXTRA_ERROR, attachRequestId(ERROR_SERVICE_NOT_AVAILABLE, requestId));
            return result;
        }
    }

    static RegisterResponse registerInternal(Context context, GcmDatabase database, RegisterRequest request)
            throws IOException {
        // The server category is not the local APK. Never read a co-installed provider's version or target SDK.
        prepare(context, request, context.getPackageName());
        request.internalSubscription();
        // A failed service request must never delete a registration shared with another scope.
        return registrationAllowed(context, database, request) ? request.getResponse() : null;
    }

    private static void prepare(Context context, RegisterRequest request, String localPackage) {
        if (localPackage != null) {
            ExtendedPackageInfo packageInfo = new ExtendedPackageInfo(context, localPackage);
            if (request.appVersion <= 0)
                request.appVersion = packageInfo.getShortVersionCode();
            if (request.appSignature == null) {
                request.appSignature = packageInfo.getFirstCertificateSha1Hex();
            }
            if (!request.delete) {
                request.sdkVersion = packageInfo.getTargetSdkVersion();
                if (!request.hasExtraParam(GcmConstants.EXTRA_APP_VERSION_NAME))
                    request.extraParam(GcmConstants.EXTRA_APP_VERSION_NAME, packageInfo.getVersionName());
            }
        }
    }

    private static boolean registrationAllowed(Context context, GcmDatabase database, RegisterRequest request) {
        GcmDatabase.App app = database.getApp(request.app);
        GcmPrefs prefs = GcmPrefs.get(context);
        if (!prefs.isEnabled() || !CheckinPreferences.isEnabled(context)) return false;
        if (app == null ? prefs.getConfirmNewApps() : !app.allowRegister) return false;
        LastCheckinInfo current = LastCheckinInfo.read(context);
        return CheckinState.isUsable(current) && request.androidId == current.getAndroidId()
                && request.securityToken == current.getSecurityToken();
    }

    private static RegisterResponse sendRegistration(Context context, GcmDatabase database,
                                                     RegisterRequest request, boolean cleanup) throws IOException {
        if (!registrationAllowed(context, database, request)) throw new IOException("Registration unavailable");

        if (!cleanup) return request.getResponse();
        // An invalid FID may have no local registration. Delete only on the server.
        try {
            return request.delete(true).getResponse();
        } finally {
            request.delete(false);
        }
    }

    private static Bundle handleResponse(GcmDatabase database, RegisterRequest request,
                                         RegisterResponse response, String requestId) {
        Bundle result = new Bundle();
        long retrySeconds = response.retrySeconds(System.currentTimeMillis());
        if (retrySeconds >= 0) result.putLong(EXTRA_RETRY_AFTER, retrySeconds);

        if (request.delete && response.confirmsDeletion(request.app, request.sender)) {
            database.noteAppUnregistered(request.app, request.appSignature);
            result.putString(EXTRA_UNREGISTERED, attachRequestId(request.app, requestId));
        } else if (!request.delete && response.error == null && response.token != null && !response.token.isEmpty()) {
            database.noteAppRegistered(request.app, request.appSignature, response.token);
            result.putString(EXTRA_REGISTRATION_ID, attachRequestId(response.token, requestId));
        } else {
            String error = response.error == null ? ERROR_SERVICE_NOT_AVAILABLE : response.error;
            database.noteAppRegistrationError(request.app, error);
            result.putString(EXTRA_ERROR, attachRequestId(error, requestId));
        }
        return result;
    }

    public static String attachRequestId(String msg, String requestId) {
        if (requestId == null) return msg;
        return "|ID|" + requestId + "|" + msg;
    }
}

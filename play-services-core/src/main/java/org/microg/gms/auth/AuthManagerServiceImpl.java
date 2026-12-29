/*
 * Copyright (C) 2013-2017 microG Project Team
 * Modified by lavin33, 2026-12-04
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
 */

package org.microg.gms.auth;

import android.Manifest;
import android.accounts.Account;
import android.accounts.AccountManager;
import android.annotation.SuppressLint;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.Base64;
import android.util.Log;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

import com.google.android.auth.IAuthManagerService;
import com.google.android.gms.R;
import com.google.android.gms.auth.AccountChangeEventsRequest;
import com.google.android.gms.auth.AccountChangeEventsResponse;
import com.google.android.gms.auth.GetHubTokenInternalResponse;
import com.google.android.gms.auth.GetHubTokenRequest;
import com.google.android.gms.auth.HasCapabilitiesRequest;
import com.google.android.gms.auth.TokenData;
import com.google.android.gms.common.api.Scope;

import org.microg.gms.accountaction.AccountNotificationKt;
import org.microg.gms.accountaction.AuthError;
import org.microg.gms.auth.login.AccountRepairActivity;
import org.microg.gms.auth.login.LoginActivity;
import org.microg.gms.auth.capabilities.HasCapabilitiesHandler;
import org.microg.gms.common.GooglePackagePermission;
import org.microg.gms.common.PackageUtils;
import org.microg.gms.ui.UnpackingRedirectActivity;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

import static android.accounts.AccountManager.*;
import static android.os.Build.VERSION.SDK_INT;
import static org.microg.gms.auth.AskPermissionActivity.EXTRA_CONSENT_DATA;

public class AuthManagerServiceImpl extends IAuthManagerService.Stub {
    private static final String TAG = "GmsAuthManagerSvc";

    public static final String KEY_ACCOUNT_FEATURES = "account_features";
    public static final String KEY_AUTHORITY = "authority";
    public static final String KEY_CALLBACK_INTENT = "callback_intent";
    public static final String KEY_CALLER_UID = "callerUid";
    public static final String KEY_ANDROID_PACKAGE_NAME = "androidPackageName";
    public static final String KEY_CLIENT_PACKAGE_NAME = "clientPackageName";
    public static final String KEY_HANDLE_NOTIFICATION = "handle_notification";
    public static final String KEY_REQUEST_ACTIONS = "request_visible_actions";
    public static final String KEY_REQUEST_VISIBLE_ACTIVITIES = "request_visible_actions";
    public static final String KEY_SUPPRESS_PROGRESS_SCREEN = "suppressProgressScreen";
    public static final String KEY_SYNC_EXTRAS = "sync_extras";
    public static final String KEY_DELEGATION_TYPE = "delegation_type";
    public static final String KEY_DELEGATEE_USER_ID = "delegatee_user_id";

    public static final String KEY_ERROR = "Error";
    public static final String KEY_USER_RECOVERY_INTENT = "userRecoveryIntent";
    public static final String KEY_USER_RECOVERY_PENDING_INTENT = "userRecoveryPendingIntent";

    private final Context context;

    public AuthManagerServiceImpl(Context context) {
        this.context = context;
    }

    @Override
    public Bundle getToken(String accountName, String scope, Bundle extras) {
        return getTokenWithAccount(new Account(accountName, AuthConstants.DEFAULT_ACCOUNT_TYPE), scope, extras);
    }

    private List<Scope> getScopes(String scope) {
        if (scope == null) return null;
        String[] strings = scope.split(" ");
        List<Scope> res = new ArrayList<Scope>();
        for (String string : strings) {
            res.add(new Scope(string));
        }
        return res;
    }

    @Override
    public AccountChangeEventsResponse getChangeEvents(AccountChangeEventsRequest request) {
        return new AccountChangeEventsResponse();
    }

    @Override
    public Bundle getTokenWithAccount(Account account, String scope, Bundle extras) {
        Bundle result = new Bundle();
        if (account == null || !ConsentPolicy.hasValue(account.name) || !ConsentPolicy.hasValue(scope)
                || extras == null) {
            result.putString(KEY_ERROR, "BadRequest");
            return result;
        }
        String packageName = extras.getString(KEY_ANDROID_PACKAGE_NAME);
        if (packageName == null || packageName.isEmpty())
            packageName = extras.getString(KEY_CLIENT_PACKAGE_NAME);
        packageName = PackageUtils.getAndCheckCallingPackage(context, packageName, extras.getInt(KEY_CALLER_UID, 0), extras.getInt(KEY_CALLER_PID, 0));
        if (!ConsentPolicy.hasValue(packageName)) throw new SecurityException("Missing calling package");
        boolean notify = extras.getBoolean(KEY_HANDLE_NOTIFICATION, false);

        scope = Objects.equals(AuthConstants.SCOPE_OAUTH2, scope) ? AuthConstants.SCOPE_EM_OP_PRO : scope;

        boolean tokenRequest = !AuthConstants.SCOPE_GET_ACCOUNT_ID.equals(scope);
        if (tokenRequest) Log.d(TAG, "Token requested");

        /*
         * TODO: This scope seems to be invalid (according to https://developers.google.com/oauthplayground/),
         * but is used in some applications anyway. Removing it is unlikely a good solution, but works for now.
         */
        scope = scope.replace("https://www.googleapis.com/auth/identity.plus.page.impersonation ", "");

        result.putString(KEY_ACCOUNT_NAME, account.name);
        result.putString(KEY_ACCOUNT_TYPE, AuthConstants.DEFAULT_ACCOUNT_TYPE);
        if (!AuthConstants.DEFAULT_ACCOUNT_TYPE.equals(account.type)) {
            AuthDiagnostics.record(context, packageName, AuthEvent.ACCOUNT_MISSING);
            result.putString(KEY_ERROR, "AccountNotPresent");
            return result;
        }
        ConsentRequest request;
        AuthManager authManager;
        try {
            request = ConsentRequest.capture(context, account, scope, packageName, getCallingUid(), getCallingPid(),
                    AuthRoute.DIRECT, extras);
            authManager = request.manager(context);
        } catch (IllegalArgumentException | SecurityException e) {
            result.putString(KEY_ERROR, "BadRequest");
            return result;
        }
        authManager.setOauth2Foreground(notify ? "0" : "1");
        if (!authManager.accountExists()) {
            if (tokenRequest) Log.w(TAG, "Token account unavailable");
            AuthDiagnostics.record(context, packageName, AuthEvent.ACCOUNT_MISSING);
            result.putString(KEY_ERROR, "AccountNotPresent");
            return result;
        }
        try {
            AuthResponse res = authManager.requestAuthForRecovery(false);
            if (ConsentPolicy.hasValue(res.auth)) {
                if (tokenRequest) {
                    Log.d(TAG, "stored".equals(res.issueAdvice) ? "Token returned from cache" : "Token returned");
                }
                result.putString(KEY_AUTHTOKEN, res.auth);
                Bundle details = new Bundle();
                details.putParcelable("TokenData", new TokenData(
                        res.auth, res.expiry, scope.startsWith("oauth2:"), getScopes(res.grantedScopes)
                ));
                result.putBundle("tokenDetails", details);
                result.putString(KEY_ERROR, "OK");
            } else {
                if (tokenRequest) Log.d(TAG, "Token requires permission");
                result.putString(KEY_ERROR, AuthError.CONSENT);
                addConsentRecovery(result, request, authManager, res.consentDataBase64, notify);
            }
        } catch (AuthError error) {
            result.putString(KEY_ERROR, error.getStatus());
            if (AuthError.CONSENT.equals(error.getStatus())) {
                addConsentRecovery(result, request, authManager, null, notify);
            } else if (AuthError.REAUTH.equals(error.getStatus())) {
                Intent login = new Intent(context, AccountRepairActivity.class);
                login.putExtra(LoginActivity.EXTRA_RE_AUTH_ACCOUNT, authManager.getAccount());
                // Pre-23 pending intents allow filling in missing extras. Never accept a supplied callback.
                login.putExtra(KEY_ACCOUNT_AUTHENTICATOR_RESPONSE, (Bundle) null);
                putRecovery(result, login);
                if (notify) notifyPermission(packageName, authManager, null);
            }
        } catch (IOException e) {
            if (tokenRequest) Log.w(TAG, "Token request failed");
            result.putString(KEY_ERROR, "NetworkError");
        }
        return result;
    }

    private void addConsentRecovery(Bundle result, ConsentRequest request, AuthManager authManager,
                                    String consentData, boolean notify) {
        Intent intent = new Intent(context, AskPermissionActivity.class);
        request.attach(intent);
        intent.putExtra(KEY_ACCOUNT_AUTHENTICATOR_RESPONSE, (Bundle) null);
        byte[] encoded = null;
        if (consentData != null) {
            try {
                encoded = Base64.decode(consentData, Base64.URL_SAFE);
            } catch (IllegalArgumentException e) {
                Log.w(TAG, "Invalid consent data");
            }
        }
        intent.putExtra(EXTRA_CONSENT_DATA, encoded);
        ConsentRecovery.registerClient(context, request.getRequester(), intent);
        PendingIntent target = putRecovery(result, intent);
        if (notify) notifyPermission(request.getRequester(), authManager, target);
    }

    private PendingIntent putRecovery(Bundle result, Intent intent) {
        PendingIntent target = UnpackingRedirectActivity.createUniquePendingIntent(context, intent);
        result.putParcelable(KEY_USER_RECOVERY_INTENT, UnpackingRedirectActivity.createIntent(context, target));
        result.putParcelable(KEY_USER_RECOVERY_PENDING_INTENT, target);
        return target;
    }

    private void notifyPermission(String packageName, AuthManager authManager, PendingIntent target) {
        try {
            if (postNotification(packageName, authManager, target)) return;
        } catch (SecurityException | IllegalArgumentException | IllegalStateException e) {
            Log.w(TAG, "Notification unavailable");
        }
        try {
            AuthDiagnostics.record(context, packageName, AuthEvent.NOTIFICATION_BLOCKED, AuthRoute.DIRECT,
                    AuthPrefs.isTrustGooglePermitted(context), authManager.isPermitted());
        } catch (SecurityException | IllegalArgumentException | IllegalStateException e) {
            Log.w(TAG, "Notification decision unavailable");
        }
    }

    private boolean postNotification(String packageName, AuthManager authManager, PendingIntent target) {
        if (SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) return false;
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false;
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) return false;
        AccountNotificationKt.registerAccountNotificationChannel(context);
        if (SDK_INT >= 26) {
            android.app.NotificationChannel channel = manager.getNotificationChannel(AccountNotificationKt.CHANNEL_ID);
            if (channel == null || channel.getImportance() == NotificationManager.IMPORTANCE_NONE) return false;
        }
        if (target == null) {
            if (SDK_INT < 21) return false;
            AccountNotificationKt.sendAccountReAuthNotification(context, authManager.getAccount());
            return true;
        }
        manager.notify(packageName, 0, new NotificationCompat.Builder(context, AccountNotificationKt.CHANNEL_ID)
                .setContentIntent(target)
                .setContentTitle(context.getString(R.string.auth_notification_title))
                .setContentText(context.getString(R.string.rvx_review_notification))
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setAutoCancel(true)
                .build());
        return true;
    }

    @Override
    public Bundle getAccounts(Bundle extras) {
        PackageUtils.assertGooglePackagePermission(context, GooglePackagePermission.ACCOUNT);
        String[] accountFeatures = extras.getStringArray(KEY_ACCOUNT_FEATURES);
        String accountType = extras.getString(KEY_ACCOUNT_TYPE);
        Account[] accounts;
        if (accountFeatures != null) {
            try {
                accounts = AccountManager.get(context).getAccountsByTypeAndFeatures(accountType, accountFeatures, null, null).getResult(5, TimeUnit.SECONDS);
            } catch (Exception e) {
                Log.w(TAG, "Account lookup failed");
                return null;
            }
        } else {
            accounts = AccountManager.get(context).getAccountsByType(accountType);
        }
        Bundle res = new Bundle();
        res.putParcelableArray(KEY_ACCOUNTS, accounts);
        return res;
    }

    @Override
    public Bundle removeAccount(Account account) {
        Log.w(TAG, "Not implemented: removeAccount");
        return null;
    }

    @Override
    public Bundle requestGoogleAccountsAccess(String packageName) throws RemoteException {
        PackageUtils.assertGooglePackagePermission(context, GooglePackagePermission.ACCOUNT);
        if (SDK_INT >= 26) {
            Map<Account, Integer> visibilityForPackage = get(context).getAccountsAndVisibilityForPackage(packageName, AuthConstants.DEFAULT_ACCOUNT_TYPE);
            for (Account account : get(context).getAccountsByType(AuthConstants.DEFAULT_ACCOUNT_TYPE)) {
                Integer visibility = visibilityForPackage.get(account);
                if (visibility != null && visibility != VISIBILITY_VISIBLE) {
                    get(context).setAccountVisibility(account, packageName, VISIBILITY_VISIBLE);
                }
            }
            Bundle res = new Bundle();
            res.putString("Error", "Ok");
            return res;
        } else {
            Log.w(TAG, "Not implemented: requestGoogleAccountsAccess");
        }
        return null;
    }

    @Override
    public int hasCapabilities(HasCapabilitiesRequest request) throws RemoteException {
        PackageUtils.assertGooglePackagePermission(context, GooglePackagePermission.ACCOUNT);
        return new HasCapabilitiesHandler(context).handle(request);
    }

    @Override
    public GetHubTokenInternalResponse getHubToken(GetHubTokenRequest request, Bundle extras) throws RemoteException {
        Log.w(TAG, "Not implemented: getHubToken()");
        return null;
    }

    @Override
    @SuppressLint("MissingPermission") // Workaround bug in Android Linter
    public Bundle clearToken(String token, Bundle extras) {
        String packageName = extras.getString(KEY_ANDROID_PACKAGE_NAME);
        if (packageName == null) packageName = extras.getString(KEY_CLIENT_PACKAGE_NAME);
        packageName = PackageUtils.getAndCheckCallingPackage(context, packageName, extras.getInt(KEY_CALLER_UID, 0), extras.getInt(KEY_CALLER_PID, 0));

        if (!ConsentPolicy.hasValue(packageName)) throw new SecurityException("Missing calling package");
        if (!ConsentPolicy.hasValue(token)) {
            Bundle error = new Bundle();
            error.putString(KEY_ERROR, "BadRequest");
            error.putBoolean(KEY_BOOLEAN_RESULT, false);
            return error;
        }
        AccountManager.get(context).invalidateAuthToken(AuthConstants.DEFAULT_ACCOUNT_TYPE, token);
        AuthDiagnostics.record(context, packageName, AuthEvent.INVALIDATED);

        Bundle res = new Bundle();
        res.putString("Error", "Ok");
        res.putBoolean("booleanResult", true);
        return res;
    }

    @Override
    public boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        if (super.onTransact(code, data, reply, flags)) return true;
        Log.d(TAG, "Unknown transaction");
        return false;
    }
}

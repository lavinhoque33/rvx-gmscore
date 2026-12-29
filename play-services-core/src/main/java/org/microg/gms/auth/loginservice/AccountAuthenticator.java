/*
 * SPDX-FileCopyrightText: 2015 microG Project Team
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.auth.loginservice;

import android.accounts.AbstractAccountAuthenticator;
import android.accounts.Account;
import android.accounts.AccountAuthenticatorResponse;
import android.accounts.AccountManager;
import android.accounts.NetworkErrorException;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.util.Base64;
import android.util.Log;

import org.microg.gms.accountaction.AuthError;
import org.microg.gms.auth.*;
import org.microg.gms.auth.login.LoginActivity;
import org.microg.gms.auth.login.AccountRepairActivity;
import org.microg.gms.common.PackageUtils;
import org.microg.gms.auth.AuthResponse;
import org.microg.gms.ui.UnpackingRedirectActivity;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;

import static android.accounts.AccountManager.*;
import static android.os.Build.VERSION.SDK_INT;

public class AccountAuthenticator extends AbstractAccountAuthenticator {
    private static final String TAG = "GmsAuthenticator";
    public static final String KEY_OVERRIDE_PACKAGE = "overridePackage";
    public static final String KEY_OVERRIDE_CERTIFICATE = "overrideCertificate";
    private final Context context;

    public AccountAuthenticator(Context context) {
        super(context);
        this.context = context;
    }

    @Override
    public Bundle editProperties(AccountAuthenticatorResponse response, String accountType) {
        Log.d(TAG, "editProperties: not supported");
        throw new UnsupportedOperationException();
    }

    @Override
    public Bundle addAccount(AccountAuthenticatorResponse response, String accountType, String authTokenType,
                             String[] requiredFeatures, Bundle options) throws NetworkErrorException {
        final Bundle result = new Bundle();
        if (accountType.equals(AuthConstants.DEFAULT_ACCOUNT_TYPE)) {
            final Intent i = new Intent(context, LoginActivity.class);
            i.putExtras(options);
            i.putExtra(LoginActivity.EXTRA_TMPL, LoginActivity.TMPL_NEW_ACCOUNT);
            i.putExtra(KEY_ACCOUNT_AUTHENTICATOR_RESPONSE, response);
            result.putParcelable(KEY_INTENT, i);
            return result;
        } else if (accountType.equals(AuthConstants.WORK_ACCOUNT_TYPE)) {
            result.putInt(AccountManager.KEY_ERROR_CODE, AccountManager.ERROR_CODE_UNSUPPORTED_OPERATION);
            result.putString(AccountManager.KEY_ERROR_MESSAGE, context.getString(
                    org.microg.gms.auth.workaccount.R.string.auth_work_authenticator_add_manual_error));
        } else {
            result.putInt(AccountManager.KEY_ERROR_CODE, AccountManager.ERROR_CODE_UNSUPPORTED_OPERATION);
        }
        return result;
    }

    @Override
    public Bundle confirmCredentials(AccountAuthenticatorResponse response, Account account, Bundle options)
            throws NetworkErrorException {
        Log.d(TAG, "confirmCredentials");
        final Bundle result = new Bundle();
        result.putBoolean(AccountManager.KEY_BOOLEAN_RESULT, true);
        return result;
    }

    @Override
    public Bundle getAccountRemovalAllowed(AccountAuthenticatorResponse response, Account account)
            throws NetworkErrorException {
        if (account.type.equals(AuthConstants.WORK_ACCOUNT_TYPE)) {
            final Bundle result = new Bundle();
            result.putBoolean(AccountManager.KEY_BOOLEAN_RESULT, SDK_INT < 22);
            return result;
        }
        return super.getAccountRemovalAllowed(response, account);
    }

    @Override
    public Bundle getAuthToken(AccountAuthenticatorResponse response, Account account, String authTokenType,
                               Bundle options) throws NetworkErrorException {
        if (account == null || !ConsentPolicy.hasValue(account.name) || !ConsentPolicy.hasValue(authTokenType)
                || !(AuthConstants.DEFAULT_ACCOUNT_TYPE.equals(account.type)
                || AuthConstants.WORK_ACCOUNT_TYPE.equals(account.type))
                || options == null || options.getInt(KEY_CALLER_UID) <= 0) {
            return failure(ERROR_CODE_BAD_REQUEST, "BadRequest");
        }

        String requested = options.getString(KEY_ANDROID_PACKAGE_NAME);
        String app;
        try {
            app = PackageUtils.getAndCheckPackage(context, requested,
                    options.getInt(KEY_CALLER_UID), options.getInt(KEY_CALLER_PID));
        } catch (SecurityException e) {
            return failure(ERROR_CODE_BAD_REQUEST, "AccessDenied");
        }
        if (!ConsentPolicy.hasValue(app) || (requested != null && !requested.equals(app))) {
            return failure(ERROR_CODE_BAD_REQUEST, "AccessDenied");
        }

        AuthManager accountCheck = new AuthManager(context, account.name, app, authTokenType);
        accountCheck.route = AuthRoute.ACCOUNT_MANAGER;
        accountCheck.setAccountType(account.type);
        if (!accountCheck.accountExists()) {
            AuthDiagnostics.record(context, app, AuthEvent.ACCOUNT_MISSING);
            return failure(ERROR_CODE_BAD_REQUEST, "AccountNotPresent");
        }

        ConsentRequest request;
        AuthManager authManager;
        try {
            request = ConsentRequest.capture(context, account, authTokenType, app, options.getInt(KEY_CALLER_UID),
                    options.getInt(KEY_CALLER_PID), AuthRoute.ACCOUNT_MANAGER, options);
            authManager = request.managerIfAuthorized(context);
            if (authManager == null) {
                Bundle result = new Bundle();
                Intent i = new Intent(context, AskPackageOverrideActivity.class);
                i.putExtra(KEY_ACCOUNT_AUTHENTICATOR_RESPONSE, response);
                request.attach(i);
                result.putParcelable(KEY_INTENT, UnpackingRedirectActivity.exposeUniqueIntent(context, i));
                return result;
            }
        } catch (IllegalArgumentException | SecurityException e) {
            return failure(ERROR_CODE_BAD_REQUEST, "AccessDenied");
        }

        String consentData;
        try {
            AuthResponse res = authManager.requestAuthForRecovery(true);
            if (res == null) return failure(ERROR_CODE_INVALID_RESPONSE, "Unknown");
            if (ConsentPolicy.hasValue(res.auth)) {
                Bundle result = new Bundle();
                result.putString(KEY_ACCOUNT_TYPE, account.type);
                result.putString(KEY_ACCOUNT_NAME, account.name);
                result.putString(KEY_AUTHTOKEN, res.auth);
                return result;
            }
            consentData = res.consentDataBase64;
        } catch (AuthError error) {
            switch (ConsentPolicy.action(error)) {
                case REPAIR:
                    return createReAuthIntentResult(response, account);
                case RETRY:
                    throw new NetworkErrorException(error.getStatus());
                case DENIED:
                    return failure(ERROR_CODE_CANCELED, error.getStatus());
                case BAD_REQUEST:
                    return failure(ERROR_CODE_BAD_REQUEST, error.getStatus());
                case ASK:
                    consentData = null;
                    break;
                default:
                    return failure(ERROR_CODE_INVALID_RESPONSE, error.getStatus());
            }
        } catch (IOException e) {
            throw new NetworkErrorException("NetworkError");
        }

        Intent intent = new Intent(context, AskPermissionActivity.class);
        intent.putExtra(KEY_ACCOUNT_AUTHENTICATOR_RESPONSE, response);
        request.attach(intent);
        byte[] encoded = null;
        if (consentData != null) {
            try {
                encoded = Base64.decode(consentData, Base64.URL_SAFE);
            } catch (IllegalArgumentException e) {
                Log.w(TAG, "Invalid consent data");
            }
        }
        intent.putExtra(AskPermissionActivity.EXTRA_CONSENT_DATA, encoded);
        ConsentRecovery.registerClient(context, request, intent, authManager);
        Bundle result = new Bundle();
        result.putParcelable(KEY_INTENT, UnpackingRedirectActivity.exposeUniqueIntent(context, intent));
        return result;
    }

    private static Bundle failure(int code, String status) {
        Bundle result = new Bundle();
        result.putInt(KEY_ERROR_CODE, code);
        result.putString(KEY_ERROR_MESSAGE, status);
        return result;
    }

    private Bundle createReAuthIntentResult(AccountAuthenticatorResponse response, Account account) {
        Bundle result = new Bundle();
        Intent intent = new Intent(context, AccountRepairActivity.class);
        intent.putExtra(KEY_ACCOUNT_AUTHENTICATOR_RESPONSE, response);
        intent.putExtra(KEY_ACCOUNT_TYPE, account.type);
        intent.putExtra(KEY_ACCOUNT_NAME, account.name);
        intent.putExtra(LoginActivity.EXTRA_RE_AUTH_ACCOUNT, account);
        result.putParcelable(KEY_INTENT, UnpackingRedirectActivity.exposeUniqueIntent(context, intent));
        return result;
    }

    @Override
    public String getAuthTokenLabel(String authTokenType) {
        Log.d(TAG, "getAuthTokenLabel: not supported");
        return null;
    }

    @Override
    public Bundle hasFeatures(AccountAuthenticatorResponse response, Account account, String[] features)
            throws NetworkErrorException {
        Log.d(TAG, "hasFeatures");
        AccountManager accountManager = AccountManager.get(context);
        String services = accountManager.getUserData(account, "services");
        boolean res = true;
        if (services != null) {
            List<String> servicesList = Arrays.asList(services.split(","));
            for (String feature : features) {
                if (feature.startsWith("service_") && !servicesList.contains(feature.substring(8))) {
                    Log.d(TAG, "hasFeatures: requested service not supported");
                    res = false;
                } else if (!feature.startsWith("service_") && !servicesList.contains(feature)) {
                    Log.d(TAG, "hasFeatures: requested feature not supported");
                    res = false;
                }
            }
        } else {
            res = false;
        }
        Bundle result = new Bundle();
        result.putBoolean(KEY_BOOLEAN_RESULT, res);
        return result;
    }

    @Override
    public Bundle updateCredentials(AccountAuthenticatorResponse response, Account account, String authTokenType,
                                    Bundle options) throws NetworkErrorException {
        Log.d(TAG, "updateCredentials: not supported");
        return null;
    }
}

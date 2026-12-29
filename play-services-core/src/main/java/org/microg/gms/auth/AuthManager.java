/*
 * SPDX-FileCopyrightText: 2023 microG Project Team
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.auth;

import android.accounts.Account;
import android.accounts.AccountManager;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.util.Log;

import androidx.annotation.NonNull;
import org.microg.gms.accountaction.AccountHealth;
import org.microg.gms.accountaction.AuthError;
import org.microg.gms.accountaction.ErrorResolverKt;
import org.microg.gms.accountaction.Reauthenticate;
import org.microg.gms.accountaction.Resolution;
import org.microg.gms.common.Constants;
import org.microg.gms.common.NotOkayException;
import org.microg.gms.common.PackageSpoofUtils;
import org.microg.gms.common.PackageUtils;
import org.microg.gms.settings.SettingsContract;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

import static android.content.pm.ApplicationInfo.FLAG_SYSTEM;
import static android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP;
import static android.os.Build.VERSION.SDK_INT;
import static org.microg.gms.auth.AuthPrefs.isTrustGooglePermitted;

public class AuthManager {

    private static final String TAG = "GmsAuthManager";
    public static final String PERMISSION_TREE_BASE = "com.google.android.googleapps.permission.GOOGLE_AUTH.";
    public static final String PREF_AUTH_VISIBLE = SettingsContract.Auth.VISIBLE;
    public static final int ONE_HOUR_IN_SECONDS = 60 * 60;
    public Map<Object, Object> dynamicFields = new HashMap<>();
    private final Context context;
    private final String accountName;
    private final String packageName;
    private final String service;
    private AccountManager accountManager;
    private Account account;
    private String packageSignature;
    private String accountType;


    private int delegationType;
    private String delegateeUserId;
    private String oauth2Foreground;
    private String oauth2Prompt;
    private String itCaveatTypes;
    private String tokenRequestOptions;
    public String includeEmail;
    public String includeProfile;
    public String includeGrantedScopes;
    public boolean isGmsApp;
    public boolean ignoreStoredPermission = false;
    public boolean forceRefreshToken = false;
    private boolean confirmingPermission;

    public AuthManager(Context context, String accountName, String packageName, String service) {
        this.context = context;
        this.accountName = accountName;
        this.packageName = packageName;
        this.service = service;
    }

    public String getAccountType() {
        if (accountType == null)
            accountType = AuthConstants.DEFAULT_ACCOUNT_TYPE;
        return accountType;
    }

    public void setAccountType(String accountType) {
        this.accountType = accountType;
    }

    public AccountManager getAccountManager() {
        if (accountManager == null)
            accountManager = AccountManager.get(context);
        return accountManager;
    }

    public Account getAccount() {
        if (account == null)
            account = new Account(accountName, getAccountType());
        return account;
    }

    public void setPackageSignature(String packageSignature) {
        this.packageSignature = packageSignature;
    }

    public String getPackageSignature() {
        if (packageSignature == null)
            packageSignature = PackageUtils.firstSignatureDigest(context, packageName);
        return packageSignature;
    }

    public String buildTokenKey(String service) {
        Uri.Builder builder = Uri.EMPTY.buildUpon();
        if (delegationType != 0 && delegateeUserId != null)
            builder.appendQueryParameter("delegation_type", Integer.toString(delegationType))
                    .appendQueryParameter("delegatee_user_id", delegateeUserId);
        if (tokenRequestOptions != null) builder.appendQueryParameter("token_request_options", tokenRequestOptions);
        if (includeEmail != null) builder.appendQueryParameter("include_email", includeEmail);
        if (includeProfile != null) builder.appendQueryParameter("include_profile", includeProfile);
        String query = builder.build().getEncodedQuery();
        return packageName + ":" + getPackageSignature() + ":" + service + (query != null ? ("?" + query) : "");
    }

    public String buildTokenKey() {
        return buildTokenKey(service);
    }

    public String buildPermKey() {
        return "perm." + buildTokenKey();
    }

    public void setPermitted(boolean value) {
        setScopePermission(value);
        if (value) makeVisible();
    }

    // During consent the scope is provisional. Do not change Android visibility on a failed request.
    private void setScopePermission(boolean value) {
        String key = buildPermKey();
        if (value) LocalAccess.track(context, getAccount(), packageName, key);
        setUserData(key, value ? "1" : "0");
    }

    private void makeVisible() {
        if (SDK_INT >= 26 && packageName != null) {
            getAccountManager().setAccountVisibility(getAccount(), packageName, AccountManager.VISIBILITY_VISIBLE);
        }
    }

    public boolean isPermitted() {
        if (!service.startsWith("oauth")) {
            if (context.getPackageManager().checkPermission(PERMISSION_TREE_BASE + service, packageName) == PackageManager.PERMISSION_GRANTED) {
                return true;
            }
        }
        String key = buildPermKey();
        if (!"1".equals(getUserData(key))) return false;
        LocalAccess.track(context, getAccount(), packageName, key);
        return "1".equals(getUserData(key));
    }

    public void setExpiry(long expiry) {
        setUserData(buildExpireKey(), Long.toString(expiry));
    }

    public String getUserData(String key) {
        return getAccountManager().getUserData(getAccount(), key);
    }

    public void setUserData(String key, String value) {
        getAccountManager().setUserData(getAccount(), key, value);
    }

    public void setDelegation(int delegationType, String delegateeUserId) {
        if (delegationType != 0 && delegateeUserId != null) {
            this.delegationType = delegationType;
            this.delegateeUserId = delegateeUserId;
        } else {
            this.delegationType = 0;
            this.delegateeUserId = null;
        }
    }

    public void setOauth2Foreground(String oauth2Foreground) {
        this.oauth2Foreground = oauth2Foreground;
    }

    public void setOauth2Prompt(String oauth2Prompt) {
        this.oauth2Prompt = oauth2Prompt;
    }

    public void setItCaveatTypes(String itCaveatTypes) {
        this.itCaveatTypes = itCaveatTypes;
    }

    public void setTokenRequestOptions(String tokenRequestOptions) {
        this.tokenRequestOptions = tokenRequestOptions;
    }

    public void putDynamicFiled(Object key, Object value) {
        this.dynamicFields.put(key, value);
    }

    public boolean accountExists() {
        for (Account refAccount : getAccountManager().getAccountsByType(getAccountType())) {
            if (refAccount.name.equalsIgnoreCase(accountName)) return true;
        }
        return false;
    }

    public String peekAuthToken() {
        Log.d(TAG, "peekAuthToken");
        String key = buildTokenKey();
        if (getAccountManager().peekAuthToken(getAccount(), key) == null) return null;
        LocalAccess.track(context, getAccount(), packageName, "perm." + key);
        return getAccountManager().peekAuthToken(getAccount(), key);
    }

    public String getAuthToken() {
        if (service.startsWith("weblogin:") || forceRefreshToken) return null;
        String token = peekAuthToken();
        long expiry = token == null ? -1 : getExpiry();
        AuthEvent result = AuthPolicy.cache(token, expiry, System.currentTimeMillis() / 1000L);
        AuthDiagnostics.record(context, packageName, result);
        return result == AuthEvent.CACHE_HIT ? token : null;
    }

    public String buildExpireKey() {
        return "EXP." + buildTokenKey();
    }

    public long getExpiry() {
        String exp = getUserData(buildExpireKey());
        if (exp == null) return -1;
        try {
            return Long.parseLong(exp);
        } catch (NumberFormatException invalidExpiry) {
            return -1;
        }
    }

    public void setAuthToken(String auth) {
        setAuthToken(service, auth);
    }

    public void setAuthToken(String service, String auth) {
        setAuthToken(service, auth, null);
    }

    private void setAuthToken(String service, String auth, String grantedScopes) {
        String key = buildTokenKey(service);
        if (auth != null) LocalAccess.track(context, getAccount(), packageName, "perm." + key);
        setUserData("GRANTS." + key, GrantedScopes.encode(auth, grantedScopes));
        getAccountManager().setAuthToken(getAccount(), key, auth);
        if (auth != null) makeVisible();
    }

    public void invalidateAuthToken() {
        String authToken = peekAuthToken();
        invalidateAuthToken(authToken);
    }

    @SuppressLint("MissingPermission")
    public void invalidateAuthToken(String auth) {
        if (!ConsentPolicy.hasValue(auth)) return;
        String key = "GRANTS." + buildTokenKey();
        if (GrantedScopes.decode(auth, getUserData(key)) != null) setUserData(key, null);
        getAccountManager().invalidateAuthToken(getAccountType(), auth);
        AuthDiagnostics.record(context, packageName, AuthEvent.INVALIDATED);
    }

    public void storeResponse(AuthResponse response) {
        if (service.startsWith("weblogin:")) return;
        if (response.accountId != null)
            setUserData("GoogleUserId", response.accountId);
        if (response.Sid != null)
            setAuthToken("SID", response.Sid);
        if (response.LSid != null)
            setAuthToken("LSID", response.LSid);
        if (response.auth != null && (response.expiry != 0 || response.storeConsentRemotely)) {
            setAuthToken(service, response.auth, response.grantedScopes);
            if (response.expiry > 0) {
                setExpiry(response.expiry);
            } else {
                setExpiry(System.currentTimeMillis() / 1000 + ONE_HOUR_IN_SECONDS); // make valid for one hour by default
            }
        }
    }

    private boolean isSystemApp() {
        try {
            int flags = context.getPackageManager().getApplicationInfo(packageName, 0).flags;
            return (flags & FLAG_SYSTEM) > 0 || (flags & FLAG_UPDATED_SYSTEM_APP) > 0;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    /** Only after user approval. Never satisfy a consent challenge from an earlier cached token. */
    @NonNull
    public AuthResponse requestAfterApproval(boolean legacy) throws IOException {
        AuthResponse result = ConsentPolicy.approve(new ConsentPolicy.Permission() {
            @Override
            public boolean isGranted() {
                return isPermitted();
            }

            @Override
            public void setGranted(boolean granted) {
                setScopePermission(granted);
            }

            @Override
            public AuthResponse requestToken(boolean mode) throws IOException {
                confirmingPermission = true;
                try {
                    return requestAuthWithBackgroundResolution(mode);
                } finally {
                    confirmingPermission = false;
                }
            }
        }, legacy);
        if (result.auth != null) makeVisible();
        return result;
    }

    @NonNull
    public AuthResponse requestAuthWithBackgroundResolution(boolean legacy) throws IOException {
        try {
            return requestAuthWithBackgroundResolution(legacy, true);
        } catch (NotOkayException rejection) {
            throw AuthError.fromRejection(rejection);
        }
    }

    @NonNull
    public AuthResponse requestAuthForRecovery(boolean legacy) throws IOException {
        try {
            return requestAuthWithBackgroundResolution(legacy, false);
        } catch (NotOkayException rejection) {
            AuthError error = AuthError.fromRejection(rejection);
            if (!AuthError.CONSENT.equals(error.getStatus())) throw error;

            AuthResponse consent = new AuthResponse();
            consent.consentDataBase64 = AuthError.consentData(rejection.getResponseBody());
            return consent;
        }
    }

    private AuthResponse requestAuthWithBackgroundResolution(boolean legacy, boolean notifyReauth) throws IOException {
        try {
            return requestAuth(legacy);
        } catch (AuthError error) {
            if (notifyReauth && AuthError.REAUTH.equals(error.getStatus())) {
                ErrorResolverKt.initiateFromBackgroundBlocking(
                        Reauthenticate.INSTANCE, context, getAccount(), () -> requestAuth(legacy));
            }
            throw error;
        } catch (NotOkayException rejection) {
            String body = rejection.getResponseBody();
            Resolution resolution = body == null ? null : ErrorResolverKt.resolveAuthErrorMessage(context, body);
            if (resolution == null || (!notifyReauth && resolution instanceof Reauthenticate)) throw rejection;

            AuthResponse response = ErrorResolverKt.initiateFromBackgroundBlocking(
                    resolution, context, getAccount(), () -> requestAuth(legacy)
            );
            if (response == null) throw rejection;
            return response;
        }
    }

    @NonNull
    public AuthResponse requestAuthWithForegroundResolution(boolean legacy) throws IOException {
        try {
            return requestAuth(legacy);
        } catch (AuthError error) {
            if (AuthError.REAUTH.equals(error.getStatus())) {
                ErrorResolverKt.initiateFromForegroundBlocking(
                        Reauthenticate.INSTANCE, context, getAccount(), () -> requestAuth(legacy));
            }
            throw error;
        } catch (NotOkayException rejection) {
            String body = rejection.getResponseBody();
            Resolution resolution = body == null ? null : ErrorResolverKt.resolveAuthErrorMessage(context, body);
            if (resolution != null) {
                AuthResponse response = ErrorResolverKt.initiateFromForegroundBlocking(
                        resolution, context, getAccount(), () -> requestAuth(legacy));
                if (response != null) return response;
            }
            throw AuthError.fromRejection(rejection);
        }
    }

    @NonNull
    public AuthResponse requestAuth(boolean legacy) throws IOException {
        if (service.equals(AuthConstants.SCOPE_GET_ACCOUNT_ID)) {
            AuthResponse response = new AuthResponse();
            response.accountId = response.auth = getAccountManager().getUserData(getAccount(), "GoogleUserId");
            if (!ConsentPolicy.hasValue(response.auth)) throw AuthError.invalidResponse();
            return response;
        }
        if (!forceRefreshToken && !confirmingPermission && (isPermitted() || isTrustGooglePermitted(context))) {
            String token = getAuthToken();
            if (token != null) {
                AuthResponse response = new AuthResponse();
                response.issueAdvice = "stored";
                response.auth = token;
                response.grantedScopes = GrantedScopes.decode(token, getUserData("GRANTS." + buildTokenKey()));
                response.expiry = getExpiry();
                return response;
            }
        }
        String credential = getAccountManager().getPassword(getAccount());
        if (!ConsentPolicy.hasValue(credential)) {
            if (!accountExists()) {
                AuthDiagnostics.record(context, packageName, AuthEvent.ACCOUNT_MISSING);
                throw AuthError.missingAccount();
            }
            AccountHealth.missingCredential(getAccountManager(), getAccount());
            AuthDiagnostics.record(context, packageName, AuthEvent.MISSING_CREDENTIAL);
            throw AuthError.missingCredential();
        }
        AuthRequest request = new AuthRequest().fromContext(context)
                .source("android")
                .app(
                        PackageSpoofUtils.spoofPackageName(context.getPackageManager(), packageName),
                        PackageSpoofUtils.spoofStringSignature(context.getPackageManager(), packageName, getPackageSignature())
                ).email(accountName)
                .token(credential)
                .service(service)
                .delegation(delegationType, delegateeUserId)
                .oauth2Foreground(oauth2Foreground)
                .oauth2Prompt(oauth2Prompt)
                .oauth2IncludeProfile(includeProfile)
                .oauth2IncludeEmail(includeEmail)
                .includeGrantedScopes(includeGrantedScopes)
                .itCaveatTypes(itCaveatTypes)
                .tokenRequestOptions(tokenRequestOptions)
                .systemPartition(isSystemApp())
                .hasPermission(!ignoreStoredPermission && isPermitted())
                .putDynamicFiledMap(dynamicFields);
        if (isGmsApp) {
            request.appIsGms();
        }
        if (legacy) {
            request.callerIsGms().calledFromAccountManager();
        } else {
            request.callerIsApp();
        }
        AuthResponse response;
        try {
            response = request.getResponse();
        } catch (NotOkayException rejection) {
            AuthError error = AuthError.fromRejection(rejection);
            AuthDiagnostics.renewal(context, packageName, AuthEvent.rejection(error.getStatus()));
            if (rejection.isTemporary()) throw error;
            AccountHealth.rejection(getAccountManager(), getAccount(), rejection.getResponseBody());
            throw rejection;
        } catch (IOException failure) {
            AuthDiagnostics.renewal(context, packageName, AuthEvent.NETWORK_ERROR);
            throw failure;
        }

        // A response may require consent even on HTTP 200. Never cache a bearer token from such a response.
        boolean permitted = isPermitted() || (!confirmingPermission && isTrustGooglePermitted(context));
        AuthEvent outcome = AuthPolicy.result(response);
        if (!permitted && outcome == AuthEvent.RENEWED) {
            response.auth = null;
            response.grantedScopes = null;
            response.issueAdvice = "consent";
            AuthDiagnostics.record(context, packageName, AuthEvent.CONSENT_REQUIRED);
            return response;
        }
        // Internal account messaging needs the actual granted scopes alongside its token metadata.
        if (permitted && outcome == AuthEvent.UNKNOWN_ERROR && response.auths != null
                && response.itMetadata != null && Constants.GMS_PACKAGE_NAME.equals(packageName)) {
            response.auth = null;
            response.grantedScopes = GrantedScopes.normalize(response.grantedScopes);
            return response;
        }
        if (outcome == AuthEvent.RENEWED) {
            response.grantedScopes = GrantedScopes.normalize(response.grantedScopes);
            storeResponse(response);
        } else {
            response.auth = null;
            response.grantedScopes = null;
            if (outcome == AuthEvent.CONSENT_REQUIRED && !"remote_consent".equals(response.issueAdvice)) {
                response.issueAdvice = "consent";
            }
        }
        AuthDiagnostics.renewal(context, packageName, outcome);
        if (outcome == AuthEvent.UNKNOWN_ERROR) throw AuthError.invalidResponse();
        return response;
    }

    public String getService() {
        return service;
    }
}

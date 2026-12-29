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
import java.util.List;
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
    private String requester;
    private String installedSigner;
    private String oauthClient;
    private GrantIdentity identity;
    public AuthRoute route = AuthRoute.OTHER;


    private int delegationType;
    private String delegateeUserId;
    private String oauth2Foreground;
    private String oauth2Prompt;
    private String itCaveatTypes;
    private String tokenRequestOptions;
    private String includeEmail;
    private String includeProfile;
    public String includeGrantedScopes;
    public boolean isGmsApp;
    public boolean ignoreStoredPermission = false;
    public boolean forceRefreshToken = false;
    private boolean confirmingPermission;

    public AuthManager(Context context, String accountName, String packageName, String service) {
        this.context = context;
        this.accountName = accountName;
        this.packageName = packageName;
        this.requester = packageName;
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
        identity = null;
    }

    public void setInstalledSigner(String signer) {
        installedSigner = signer;
        identity = null;
    }

    public void setOverrideRequester(String requester) {
        this.requester = requester;
        identity = null;
    }

    public void setOAuthClient(String clientId) {
        oauthClient = clientId;
        identity = null;
    }

    public String getIncludeEmail() {
        return includeEmail;
    }

    public void setIncludeEmail(String value) {
        includeEmail = value;
        identity = null;
    }

    public String getIncludeProfile() {
        return includeProfile;
    }

    public void setIncludeProfile(String value) {
        includeProfile = value;
        identity = null;
    }

    public String getPackageSignature() {
        if (packageSignature == null)
            packageSignature = PackageUtils.firstSignatureDigest(context, packageName);
        return packageSignature;
    }

    private String legacyKey(String service, String options) {
        Uri.Builder builder = Uri.EMPTY.buildUpon();
        if (delegationType != 0 && delegateeUserId != null)
            builder.appendQueryParameter("delegation_type", Integer.toString(delegationType))
                    .appendQueryParameter("delegatee_user_id", delegateeUserId);
        if (options != null) builder.appendQueryParameter("token_request_options", options);
        if (includeEmail != null) builder.appendQueryParameter("include_email", includeEmail);
        if (includeProfile != null) builder.appendQueryParameter("include_profile", includeProfile);
        String query = builder.build().getEncodedQuery();
        return packageName + ":" + getPackageSignature() + ":" + service + (query != null ? ("?" + query) : "");
    }

    private boolean internal() {
        return Constants.GMS_PACKAGE_NAME.equals(requester) || context.getPackageName().equals(requester);
    }

    private GrantIdentity identity(String forService) {
        if (identity != null && service.equals(forService)) return identity;
        String effective = getPackageSignature();
        if (!ConsentPolicy.hasValue(effective)) throw new SecurityException("Missing package signature");
        PackageManager pm = context.getPackageManager();
        GrantIdentity result = GrantIdentity.forApp(pm, requester, installedSigner, packageName, effective,
                PackageSpoofUtils.spoofPackageName(pm, packageName), forService, oauthClient,
                delegationType, delegateeUserId, includeEmail, includeProfile, legacyKey(forService, null));
        if (service.equals(forService)) identity = result;
        return result;
    }

    private String buildTokenKey(String forService) {
        if (internal()) return legacyKey(forService, tokenRequestOptions);
        return identity(forService).tokenKey(tokenRequestOptions);
    }

    private String buildTokenKey() {
        return buildTokenKey(service);
    }

    private String buildPermKey() {
        return internal() ? "perm." + buildTokenKey() : identity(service).getPermissionKey();
    }

    public GrantShape reviewShape() {
        return identity(service).shape();
    }

    public AuthDecision decision(boolean trust, boolean granted) {
        if (internal()) return null;
        // Android can independently authorize a non-OAuth service without constructing a grant key.
        GrantShape shape = identity == null ? null : identity.shape();
        RequestInfo info = shape == null ? RequestInfo.Companion.classify(service, null, delegationType != 0)
                : shape.getInfo();
        GrantRelation relation = granted ? GrantRelation.MATCHING : GrantRelation.UNKNOWN;
        if (!granted && shape != null && !trust && !confirmingPermission) {
            relation = LocalAccess.relation(context, getAccount(), requester, shape);
            if (relation == GrantRelation.MATCHING) relation = GrantRelation.UNKNOWN;
        }
        return new AuthDecision(route, trust, granted, info.withRelation(relation));
    }

    public List<String> tokensForRevocation() {
        GrantIdentity grant = identity(service);
        String legacy = grant.legacyKey(null);
        if (legacy != null && getAccountManager().peekAuthToken(getAccount(), legacy) != null) {
            LocalAccess.track(context, getAccount(), requester, "perm." + legacy);
        }
        return LocalAccess.tokens(context, getAccount(), requester, grant);
    }

    public void revokeGrant() {
        LocalAccess.revokeGrant(context, getAccount(), requester, identity(service));
        AuthDiagnostics.record(context, requester, AuthEvent.INVALIDATED);
    }

    public void setPermitted(boolean value) {
        setScopePermission(value);
        if (value) makeVisible();
    }

    private void setScopePermission(boolean value) {
        String key = buildPermKey();
        LocalAccess.track(context, getAccount(), requester, key);
        setUserData(key, value ? "1" : "0");
    }

    private void makeVisible() {
        if (SDK_INT >= 26 && requester != null) {
            getAccountManager().setAccountVisibility(getAccount(), requester, AccountManager.VISIBILITY_VISIBLE);
        }
    }

    public boolean isPermitted() {
        if (!service.startsWith("oauth") && delegationType == 0 && requester.equals(packageName)
                && context.getPackageManager().checkPermission(PERMISSION_TREE_BASE + service, requester)
                == PackageManager.PERMISSION_GRANTED) {
            return true;
        }
        String key = buildPermKey();
        String value = getUserData(key);
        if (value == null && !internal()) {
            String legacy = identity(service).legacyKey(tokenRequestOptions);
            if (legacy == null) return false;
            key = "perm." + legacy;
            value = getUserData(key);
        }
        if (!"1".equals(value)) return false;
        LocalAccess.track(context, getAccount(), requester, key);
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
        identity = null;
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

    // Only for the consent session or ID nonce generated by this broker, never opaque client extras.
    public void setTransientRequestOptions(String tokenRequestOptions) {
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
        LocalAccess.track(context, getAccount(), requester, "perm." + key);
        return getAccountManager().peekAuthToken(getAccount(), key);
    }

    public String getAuthToken() {
        return getAuthToken(isTrustGooglePermitted(context), isPermitted());
    }

    private String getAuthToken(boolean trust, boolean granted) {
        if (service.startsWith("weblogin:") || forceRefreshToken) return null;
        String token = peekAuthToken();
        long expiry = token == null ? -1 : getExpiry();
        AuthEvent result = AuthPolicy.cache(token, expiry, System.currentTimeMillis() / 1000L);
        AuthDiagnostics.record(context, requester, result, decision(trust, granted));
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
        if (auth != null) LocalAccess.track(context, getAccount(), requester, "perm." + key);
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
        AuthDiagnostics.record(context, requester, AuthEvent.INVALIDATED);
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
        return requestAfterApproval(legacy, LocalAccess.approvalRevision(context, getAccount(), requester));
    }

    @NonNull
    AuthResponse requestAfterApproval(boolean legacy, String revision) throws IOException {
        return ConsentPolicy.approve(new ConsentPolicy.Permission() {
            @Override
            public ConsentPolicy.Commit commit(AuthResponse response) {
                if (!accountExists()) return ConsentPolicy.Commit.DENIED;
                boolean covered = internal() || identity(service).coversRequestedScopes(response.grantedScopes);
                boolean current = LocalAccess.commit(context, getAccount(), requester, revision, () -> {
                    if (!covered) return;
                    storeResponse(response);
                    setPermitted(true);
                    if (!"1".equals(getUserData(buildPermKey()))) throw new SecurityException();
                });
                if (!current) return ConsentPolicy.Commit.DENIED;
                return covered ? ConsentPolicy.Commit.SAVED : ConsentPolicy.Commit.INCOMPLETE;
            }

            @Override
            public void report(AuthEvent result) {
                AuthDiagnostics.record(context, requester, result);
                if (result == AuthEvent.REVIEW_APPROVED &&
                        (route == AuthRoute.SIGN_IN || route == AuthRoute.IDENTITY)) {
                    ConsentRecovery.resolved(context, requester, getAccount(), service, oauthClient,
                            includeEmail, includeProfile, route);
                }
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
        boolean granted = isPermitted();
        boolean trust = !internal() || !granted ? isTrustGooglePermitted(context) : false;
        if (!forceRefreshToken && !confirmingPermission && (granted || trust)) {
            String token = getAuthToken(trust, granted);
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
                AuthDiagnostics.record(context, requester, AuthEvent.ACCOUNT_MISSING, decision(trust, granted));
                throw AuthError.missingAccount();
            }
            AccountHealth.missingCredential(getAccountManager(), getAccount());
            AuthDiagnostics.record(context, requester, AuthEvent.MISSING_CREDENTIAL, decision(trust, granted));
            throw AuthError.missingCredential();
        }
        String revision = internal() || confirmingPermission ? null :
                LocalAccess.revision(context, getAccount(), requester);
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
                .hasPermission(confirmingPermission || (!ignoreStoredPermission && granted))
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
            AuthDiagnostics.renewal(context, requester, AuthEvent.rejection(error.getStatus()),
                    decision(trust, granted));
            if (rejection.isTemporary()) throw error;
            AccountHealth.rejection(getAccountManager(), getAccount(), rejection.getResponseBody());
            throw rejection;
        } catch (IOException failure) {
            AuthDiagnostics.renewal(context, requester, AuthEvent.NETWORK_ERROR, decision(trust, granted));
            throw failure;
        }

        // A response may require consent even on HTTP 200. Never cache a bearer token from such a response.
        granted = isPermitted();
        trust = !internal() || !granted ? isTrustGooglePermitted(context) : false;
        boolean permitted = confirmingPermission || granted || trust;
        AuthEvent outcome = AuthPolicy.result(response);
        if (!permitted && outcome == AuthEvent.RENEWED) {
            response.auth = null;
            response.grantedScopes = null;
            response.issueAdvice = "consent";
            AuthDiagnostics.record(context, requester, AuthEvent.TOKEN_WITHHELD, decision(trust, granted));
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
            if (internal()) {
                storeResponse(response);
            } else if (!confirmingPermission && !LocalAccess.commit(context, getAccount(), requester, revision,
                    () -> storeResponse(response))) {
                RequestInfo info = reviewShape().getInfo();
                AuthDiagnostics.record(context, requester, AuthEvent.TOKEN_WITHHELD,
                        new AuthDecision(route, trust, granted, info.withRelation(GrantRelation.REVOKED)));
                throw AuthError.denied();
            }
        } else {
            response.auth = null;
            response.grantedScopes = null;
            if (outcome == AuthEvent.REMOTE_CONSENT_REQUIRED && !"remote_consent".equals(response.issueAdvice)) {
                response.issueAdvice = "consent";
            }
        }
        AuthDiagnostics.renewal(context, requester, outcome, decision(trust, granted));
        if (outcome == AuthEvent.UNKNOWN_ERROR) throw AuthError.invalidResponse();
        return response;
    }

    public String getService() {
        return service;
    }
}

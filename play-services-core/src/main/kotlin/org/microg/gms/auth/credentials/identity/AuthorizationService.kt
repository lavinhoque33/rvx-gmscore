/**
 * SPDX-FileCopyrightText: 2025 microG Project Team
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.auth.credentials.identity

import android.accounts.Account
import android.accounts.AccountManager
import android.app.PendingIntent
import android.app.PendingIntent.FLAG_IMMUTABLE
import android.app.PendingIntent.FLAG_UPDATE_CURRENT
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.BuildConfig
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.auth.api.identity.VerifyWithGoogleRequest
import com.google.android.gms.auth.api.identity.VerifyWithGoogleResult
import com.google.android.gms.auth.api.identity.internal.IAuthorizationCallback
import com.google.android.gms.auth.api.identity.internal.IAuthorizationService
import com.google.android.gms.auth.api.identity.internal.IVerifyWithGoogleCallback
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.auth.api.signin.internal.SignInConfiguration
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.common.api.Status
import com.google.android.gms.common.api.internal.IStatusCallback
import com.google.android.gms.common.internal.ConnectionInfo
import com.google.android.gms.common.internal.GetServiceRequest
import com.google.android.gms.common.internal.IGmsCallbacks
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.microg.gms.BaseService
import org.microg.gms.auth.AuthConstants
import org.microg.gms.auth.AuthDiagnostics
import org.microg.gms.auth.AuthEvent
import org.microg.gms.auth.credentials.FEATURES
import org.microg.gms.auth.signin.AuthSignInActivity
import org.microg.gms.auth.signin.SignInConfigurationService
import org.microg.gms.auth.signin.SignInFailure
import org.microg.gms.auth.signin.grantManager
import org.microg.gms.auth.signin.requirePresentAccount
import org.microg.gms.auth.signin.verifyRemoteGrants
import org.microg.gms.auth.signin.getOAuthManager
import org.microg.gms.auth.signin.getServerAuthTokenManager
import org.microg.gms.auth.signin.performSignIn
import org.microg.gms.auth.signin.performSignOut
import org.microg.gms.common.AccountUtils
import org.microg.gms.common.GmsService
import org.microg.gms.common.PackageUtils
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private const val TAG = "AuthorizationService"
private const val REVOKE_ENDPOINT = "https://oauth2.googleapis.com/revoke"

internal fun verifiedScopes(grants: String?): List<String> {
    if (grants.isNullOrBlank()) SignInFailure.UNKNOWN.reject()
    return grants.split(' ').filter { it.isNotBlank() }
}

class AuthorizationService : BaseService(TAG, GmsService.AUTH_API_IDENTITY_AUTHORIZATION) {

    override fun handleServiceRequest(callback: IGmsCallbacks, request: GetServiceRequest, service: GmsService) {
        Log.d(TAG, "handleServiceRequest start ")
        val packageName = PackageUtils.getAndCheckCallingPackage(this, request.packageName) ?: throw IllegalArgumentException("Missing package name")
        val connectionInfo = ConnectionInfo().apply { features = FEATURES }
        callback.onPostInitCompleteWithConnectionInfo(
            ConnectionResult.SUCCESS, AuthorizationServiceImpl(this, packageName, this.lifecycle).asBinder(), connectionInfo
        )
    }
}

class AuthorizationServiceImpl(val context: Context, val packageName: String, override val lifecycle: Lifecycle) : IAuthorizationService.Stub(), LifecycleOwner {

    companion object {
        private val nextRequestCode = AtomicInteger(0)
        private val httpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .callTimeout(15, TimeUnit.SECONDS)
                .followRedirects(false)
                .build()
        }
    }

    override fun authorize(callback: IAuthorizationCallback?, request: AuthorizationRequest?) {
        Log.d(TAG, "authorize called")
        lifecycleScope.launchWhenStarted {
            try {
                val result = try {
                    performAuthorize(request)
                } catch (e: Exception) {
                    if (SignInFailure.from(e) != SignInFailure.CONSENT) throw e
                    buildPendingIntentResult(request)
                }
                runCatching { callback?.onAuthorized(Status.SUCCESS, result) }
            } catch (e: Exception) {
                val status = Status(SignInFailure.from(e).status)
                runCatching { callback?.onAuthorized(status, null) }
            }
        }
    }

    private suspend fun performAuthorize(request: AuthorizationRequest?): AuthorizationResult {
        if (request == null || request.requestedScopes.isNullOrEmpty()) SignInFailure.INVALID.reject()
        if ((request.idTokenRequested || request.serverAuthCodeRequested) && request.serverClientId.isNullOrBlank()) {
            SignInFailure.INVALID.reject()
        }

        val requestAccount = request.account
        val candidate = requestAccount ?: AccountUtils.get(context).getSelectedAccount(packageName)
            ?: SignInConfigurationService.getDefaultAccount(context, packageName)
            ?: return buildPendingIntentResult(request)

        val account = try {
            requirePresentAccount(context, packageName, candidate)
        } catch (e: Exception) {
            if (requestAccount == null && SignInFailure.from(e) == SignInFailure.MISSING) {
                AccountUtils.get(context).removeSelectedAccount(packageName)
            }
            throw e
        }
        val hostedDomain = request.hostedDomainFilter
        if (!hostedDomain.isNullOrEmpty() && !account.name.endsWith("@$hostedDomain", ignoreCase = true)) {
            SignInFailure.MISSING.reject()
        }
        if (request.forceCodeForRefreshToken) return buildPendingIntentResult(request)

        val crossAccount = requestAccount != null && account.name != requestAccount.name
        val options = buildSignInOptions(request, crossAccount)
        val includeGrantedScopes = if (request.offlineAccess) "0" else "1"
        val (accessToken, signInAccount) = performSignIn(
            context, packageName, options, account, includeGrantedScopes = includeGrantedScopes
        )
        if (accessToken == null || signInAccount == null) SignInFailure.UNKNOWN.reject()

        if (requestAccount != null) {
            AccountUtils.get(context).saveSelectedAccount(packageName, requestAccount)
        }

        return AuthorizationResult(
            signInAccount.serverAuthCode,
            accessToken,
            signInAccount.idToken,
            signInAccount.grantedScopes.toList().map { it.scopeUri },
            signInAccount,
            null,
        )
    }

    private fun buildSignInOptions(request: AuthorizationRequest, crossAccount: Boolean): GoogleSignInOptions {
        return GoogleSignInOptions.Builder().apply {
            request.requestedScopes?.forEach { requestScopes(it) }
            val clientId = request.serverClientId
            if (request.idTokenRequested && clientId != null) {
                if (crossAccount) requestEmail().requestProfile()
                requestIdToken(clientId)
            }
            if (request.serverAuthCodeRequested && clientId != null) {
                requestServerAuthCode(clientId, request.forceCodeForRefreshToken)
            }
        }.build()
    }

    private suspend fun buildPendingIntentResult(request: AuthorizationRequest?): AuthorizationResult {
        val defaultAccountName = request?.account?.name ?: AccountUtils.get(context).getSelectedAccount(packageName)?.name
            ?: SignInConfigurationService.getDefaultAccount(context, packageName)?.name
        val options = GoogleSignInOptions.Builder().apply {
            request?.requestedScopes?.forEach { requestScopes(it) }
            val clientId = request?.serverClientId
            if (request?.idTokenRequested == true && clientId != null) {
                requestEmail().requestProfile().requestIdToken(clientId)
            }
            if (request?.serverAuthCodeRequested == true && clientId != null) {
                requestServerAuthCode(clientId, request.forceCodeForRefreshToken)
            }
            defaultAccountName?.let { setAccountName(it) }
        }.build()
        val intent = Intent(context, AuthSignInActivity::class.java).apply {
            `package` = BuildConfig.APPLICATION_ID
            putExtra("config", SignInConfiguration(packageName, options))
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            nextRequestCode.incrementAndGet(),
            intent,
            FLAG_UPDATE_CURRENT or FLAG_IMMUTABLE,
        )
        return AuthorizationResult(
            null, null, null,
            emptyList(),
            null,
            pendingIntent,
        )
    }

    override fun verifyWithGoogle(callback: IVerifyWithGoogleCallback?, request: VerifyWithGoogleRequest?) {
        Log.d(TAG, "verifyWithGoogle called")
        lifecycleScope.launchWhenStarted {
            val result = try {
                performVerify(request)
            } catch (e: Exception) {
                val status = Status(SignInFailure.from(e).status)
                runCatching { callback?.onVerifed(status, null) }
                return@launchWhenStarted
            }
            runCatching { callback?.onVerifed(Status.SUCCESS, result) }
        }
    }

    private suspend fun performVerify(request: VerifyWithGoogleRequest?): VerifyWithGoogleResult {
        if (request == null || request.requestedScopes.isNullOrEmpty()) SignInFailure.INVALID.reject()
        val candidate = AccountUtils.get(context).getSelectedAccount(packageName)
            ?: SignInConfigurationService.getDefaultAccount(context, packageName)
            ?: SignInFailure.REAUTH.reject()
        val account = requirePresentAccount(context, packageName, candidate)
        val scopes = request.requestedScopes.orEmpty()
        val manager = if (request.offlineAccess) {
            if (request.serverClientId.isNullOrBlank()) SignInFailure.INVALID.reject()
            val options = GoogleSignInOptions.Builder().apply {
                scopes.forEach { requestScopes(it) }
                requestServerAuthCode(request.serverClientId)
            }.build()
            getServerAuthTokenManager(context, packageName, options, account) ?: SignInFailure.INVALID.reject()
        } else {
            grantManager(context, packageName, scopes.toList(), account)
        }

        val response = manager.verifyRemoteGrants(context, packageName)
        val verified = verifiedScopes(response.grantedScopes)
        return VerifyWithGoogleResult().apply {
            if (request.offlineAccess) serverAuthToken = response.auth
            grantedScopes = verified.map { Scope(it) }
        }
    }

    override fun revokeAccess(callback: IStatusCallback?, request: RevokeAccessRequest?) {
        Log.d(TAG, "revokeAccess called")
        lifecycleScope.launchWhenStarted {
            val status = try {
                performRevoke(request)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not complete account disconnect")
                CommonStatusCodes.INTERNAL_ERROR
            }
            runCatching { callback?.onResult(Status(status)) }
        }
    }

    private suspend fun performRevoke(request: RevokeAccessRequest?): Int {
        val account = request?.account ?: return CommonStatusCodes.DEVELOPER_ERROR
        val authOptions = SignInConfigurationService.getAuthOptions(context, packageName)
        try {
            return revokeGrants(
                authOptions,
                tokenFor = { getOAuthManager(context, packageName, it, account).peekAuthToken() },
                revoke = ::revokeTokenRemotely,
                clearLocal = { performSignOut(context, packageName, it, account) }
            )
        } finally {
            AccountUtils.get(context).removeSelectedAccount(packageName)
            SignInConfigurationService.setAuthInfo(context, packageName, null, null)
        }
    }

    private suspend fun revokeTokenRemotely(token: String): Int = withContext(Dispatchers.IO) {
        val body = FormBody.Builder().add("token", token).build()
        val request = Request.Builder().url(REVOKE_ENDPOINT).post(body).build()
        httpClient.newCall(request).execute().use { it.code }
    }

    override fun clearToken(callback: IStatusCallback?, request: ClearTokenRequest?) {
        Log.d(TAG, "clearToken called")
        lifecycleScope.launchWhenStarted {
            val status = clearCachedToken(request?.token) {
                AccountManager.get(context).invalidateAuthToken(AuthConstants.DEFAULT_ACCOUNT_TYPE, it)
                AuthDiagnostics.record(context, packageName, AuthEvent.INVALIDATED)
            }
            runCatching { callback?.onResult(Status(status)) }
        }
    }

}
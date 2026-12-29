/*
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.auth.credentials.identity

import android.accounts.Account
import android.content.Context
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.CommonStatusCodes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.microg.gms.auth.AuthConstants
import org.microg.gms.auth.signin.SignInConfigurationService
import org.microg.gms.auth.signin.SignInFailure
import org.microg.gms.auth.signin.getOAuthManager
import org.microg.gms.auth.signin.includeGame
import org.microg.gms.auth.signin.performSignOut
import org.microg.gms.common.AccountUtils
import org.microg.gms.games.GamesConfigurationService
import java.util.concurrent.TimeUnit

private val revokeClient by lazy {
    OkHttpClient.Builder()
        .callTimeout(15, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()
}

private fun revokeToken(token: String): Int {
    val body = FormBody.Builder().add("token", token).build()
    val request = Request.Builder().url("https://oauth2.googleapis.com/revoke").post(body).build()
    return revokeClient.newCall(request).execute().use { it.code }
}

internal suspend fun disconnect(
    context: Context,
    packageName: String,
    requested: Account?,
    options: GoogleSignInOptions?,
    remote: Boolean
): Int = withContext(Dispatchers.IO) {
    try {
        if (requested != null && requested.type != AuthConstants.DEFAULT_ACCOUNT_TYPE) {
            return@withContext CommonStatusCodes.INVALID_ACCOUNT
        }
        val accounts = AccountUtils.get(context)
        val specified = options?.account?.takeUnless { it.name == AuthConstants.DEFAULT_ACCOUNT }
        val account = requested?.takeUnless { it.name == AuthConstants.DEFAULT_ACCOUNT }
            ?: specified
            ?: SignInConfigurationService.getDefaultAccount(context, packageName)
            ?: accounts.getSelectedAccount(packageName)
            ?: return@withContext if (remote) CommonStatusCodes.SIGN_IN_REQUIRED else CommonStatusCodes.SUCCESS
        if (account.type != AuthConstants.DEFAULT_ACCOUNT_TYPE || (specified != null && specified != account)) {
            return@withContext CommonStatusCodes.INVALID_ACCOUNT
        }

        val saved = SignInConfigurationService.takeOptions(context, packageName, account)
        val grants = signOutOptions(account, saved, options) { option ->
            option.account?.takeUnless { it.name == AuthConstants.DEFAULT_ACCOUNT }
        }
        if (accounts.getSelectedAccount(packageName) == account) accounts.removeSelectedAccount(packageName)
        fun clear(option: GoogleSignInOptions?) = performSignOut(context, packageName, option, account)
        try {
            if (remote) {
                revokeGrants(
                    grants,
                    tokensFor = { getOAuthManager(context, packageName, it, account).tokensForRevocation() },
                    revoke = { revokeToken(it) },
                    clearLocal = ::clear
                )
            } else if (clearGrants(grants, ::clear)) {
                CommonStatusCodes.SUCCESS
            } else {
                CommonStatusCodes.INTERNAL_ERROR
            }
        } finally {
            if (grants.any { it?.includeGame == true } &&
                GamesConfigurationService.getDefaultAccount(context, packageName) == account
            ) {
                GamesConfigurationService.setDefaultAccount(context, packageName, null)
            }
        }
    } catch (e: Exception) {
        SignInFailure.from(e).status
    }
}

/*
 * Copyright (C) 2026 lavin33
 * SPDX-License-Identifier: Apache-2.0
 * Written by lavin33, 2026-12-04
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.accountaction

import android.accounts.Account
import android.accounts.AccountManager
import com.google.android.gms.R

object AccountHealth {
    private const val KEY = "rvx.account.issue"
    private const val MISSING_CREDENTIAL = "MissingCredential"

    internal fun issue(body: String?): String? = when (val code = authErrorCode(body)) {
        BAD_AUTHENTICATION, AuthError.REAUTH -> AuthError.REAUTH
        "AccountDisabled", "AccountDeleted" -> code
        else -> null
    }

    @JvmStatic
    fun rejection(manager: AccountManager, account: Account, body: String?) {
        val issue = issue(body) ?: return
        manager.setUserData(account, KEY, issue)
    }

    @JvmStatic
    fun missingCredential(manager: AccountManager, account: Account) {
        manager.setUserData(account, KEY, MISSING_CREDENTIAL)
    }

    // An unrelated service can still obtain a token. Only verified account repair replaces the credential.
    @JvmStatic
    fun repaired(manager: AccountManager, account: Account) {
        if (manager.getUserData(account, KEY) != null) manager.setUserData(account, KEY, null)
    }

    fun status(manager: AccountManager, account: Account): Int = when (manager.getUserData(account, KEY)) {
        MISSING_CREDENTIAL -> R.string.rvx_account_missing_credential
        AuthError.REAUTH -> R.string.rvx_account_reauth_needed
        "AccountDisabled" -> R.string.rvx_account_disabled
        "AccountDeleted" -> R.string.rvx_account_deleted
        else -> R.string.rvx_account_present
    }
}

/*
 * SPDX-FileCopyrightText: 2023 microG Project Team
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.auth.signin

import android.accounts.Account
import android.accounts.AccountManager
import android.app.Service
import android.content.*
import android.os.*
import androidx.core.content.getSystemService
import androidx.core.os.bundleOf
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import org.microg.gms.auth.AuthConstants
import org.microg.gms.common.PackageUtils
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine

private const val PREFERENCES_NAME = "google_account_cache"
private const val DEFAULT_ACCOUNT_PREFIX = "default_google_account_"
private const val DEFAULT_SIGN_IN_OPTIONS_PREFIX = "default_sign_in_options_"

private const val MSG_GET_DEFAULT_ACCOUNT = 1
private const val MSG_SET_DEFAULT_SIGN_IN_INFO = 2
private const val MSG_CLEAR_PACKAGE = 3
private const val MSG_TAKE_ACCOUNT_OPTIONS = 4

private const val MSG_DATA_PACKAGE_NAME = "package_name"
private const val MSG_DATA_ACCOUNT = "account"
private const val MSG_DATA_SIGN_IN_OPTIONS = "google_sign_in_options"

class SignInConfigurationService : Service() {
    private val preferences: SharedPreferences
        get() = getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
    private val accountManager: AccountManager
        get() = getSystemService<AccountManager>()!!

    override fun onBind(intent: Intent?): IBinder {
        return Messenger(object : Handler(Looper.getMainLooper()) {
            override fun handleMessage(msg: Message) {
                val data = when (msg.what) {
                    MSG_GET_DEFAULT_ACCOUNT -> {
                        val packageName = msg.data?.getString(MSG_DATA_PACKAGE_NAME)
                        val account = packageName?.let { getDefaultAccount(it) }
                        bundleOf(
                            MSG_DATA_PACKAGE_NAME to packageName,
                            MSG_DATA_ACCOUNT to account
                        )
                    }

                    MSG_SET_DEFAULT_SIGN_IN_INFO -> {
                        val packageName = msg.data?.getString(MSG_DATA_PACKAGE_NAME)
                        val account = msg.data?.getParcelable<Account>(MSG_DATA_ACCOUNT)
                        val googleSignInOptions = msg.data?.getString(MSG_DATA_SIGN_IN_OPTIONS)
                        packageName?.let { setAuthInfo(it, account, googleSignInOptions) }
                        bundleOf(
                            MSG_DATA_PACKAGE_NAME to packageName,
                            MSG_DATA_ACCOUNT to account,
                            MSG_DATA_SIGN_IN_OPTIONS to googleSignInOptions,
                        )
                    }

                    MSG_CLEAR_PACKAGE -> {
                        msg.data?.getString(MSG_DATA_PACKAGE_NAME)?.let { clearPackage(it) }
                        Bundle.EMPTY
                    }

                    MSG_TAKE_ACCOUNT_OPTIONS -> {
                        val packageName = msg.data?.getString(MSG_DATA_PACKAGE_NAME)
                        val target = msg.data?.getParcelable<Account>(MSG_DATA_ACCOUNT)
                        val googleSignInOptions = if (packageName != null && target != null) {
                            takeOptions(packageName, target)
                        } else null
                        bundleOf(
                            MSG_DATA_PACKAGE_NAME to packageName,
                            MSG_DATA_SIGN_IN_OPTIONS to googleSignInOptions?.toTypedArray()
                        )
                    }

                    else -> Bundle.EMPTY
                }
                msg.replyTo?.send(Message.obtain().also {
                    it.what = msg.what
                    it.data = data
                })
            }
        }).binder
    }

    private fun getPackageNameSuffix(packageName: String): String {
        return packageName + ":" + PackageUtils.firstSignatureDigest(this, packageName)
    }

    private fun getDefaultAccount(packageName: String): Account? {
        val name = preferences.getString(DEFAULT_ACCOUNT_PREFIX + getPackageNameSuffix(packageName), null)
        if (name.isNullOrBlank()) return null
        val accounts: Array<Account> = accountManager.getAccountsByType(AuthConstants.DEFAULT_ACCOUNT_TYPE)
        for (account in accounts) {
            if (account.name.equals(name)) return account
        }
        return null
    }

    private fun readOptions(key: String): Set<String> = try {
        preferences.getStringSet(key, null).orEmpty()
    } catch (_: ClassCastException) {
        // Older versions stored a single JSON string.
        preferences.getString(key, null)?.let { setOf(it) }.orEmpty()
    }

    private fun clearPackage(packageName: String) {
        val accountPrefix = "$DEFAULT_ACCOUNT_PREFIX$packageName:"
        val optionPrefix = "$DEFAULT_SIGN_IN_OPTIONS_PREFIX$packageName:"
        val editor = preferences.edit()
        for (key in preferences.all.keys) {
            if (key.startsWith(accountPrefix) || key.startsWith(optionPrefix)) editor.remove(key)
        }
        editor.apply()
    }

    // Consume the target's options and compare-and-clear its selection in one service message.
    private fun takeOptions(packageName: String, account: Account): Set<String> {
        if (account.type != AuthConstants.DEFAULT_ACCOUNT_TYPE) return emptySet()
        val suffix = getPackageNameSuffix(packageName)
        val selection = DEFAULT_ACCOUNT_PREFIX + suffix
        val key = DEFAULT_SIGN_IN_OPTIONS_PREFIX + suffix
        val ownedKey = "$key:${account.name}"
        val selected = preferences.getString(selection, null) == account.name
        val options = readOptions(ownedKey).ifEmpty { if (selected) readOptions(key) else emptySet() }
        val editor = preferences.edit().remove(ownedKey)
        if (selected) editor.remove(selection).remove(key)
        editor.apply()
        return options
    }

    private fun setAuthInfo(packageName: String, account: Account?, optionsJson: String?) {
        val suffix = getPackageNameSuffix(packageName)
        val selection = DEFAULT_ACCOUNT_PREFIX + suffix
        val key = DEFAULT_SIGN_IN_OPTIONS_PREFIX + suffix
        val editor = preferences.edit()
        if (account == null || account.name == AuthConstants.DEFAULT_ACCOUNT) {
            // Clearing a default account is not revocation. Retain its options for a later disconnect.
            val previous = preferences.getString(selection, null)
            val legacy = readOptions(key)
            if (previous != null && legacy.isNotEmpty()) editor.putStringSet("$key:$previous", legacy)
            editor.remove(selection).remove(key)
        } else {
            // Bind legacy options to their previous owner before switching accounts.
            val previous = preferences.getString(selection, null)
            val legacy = readOptions(key)
            if (previous != null && previous != account.name && legacy.isNotEmpty()) {
                editor.putStringSet("$key:$previous", legacy)
            }
            editor.remove(key).putString(selection, account.name)
            val ownedKey = "$key:${account.name}"
            val saved = readOptions(ownedKey).ifEmpty { if (previous == account.name) legacy else emptySet() }
            // A scope-less sign-in still owns an exact OAuth grant, even after a later scoped sign-in.
            val options = optionsJson ?: GoogleSignInOptions.Builder().build().toJson()
            editor.putStringSet(ownedKey, saved + options)
        }
        editor.apply()
    }

    companion object {

        private suspend fun singleRequest(context: Context, message: Message) = suspendCoroutine { continuation ->
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                    val connection = this
                    message.replyTo = Messenger(object : Handler(Looper.myLooper() ?: Looper.getMainLooper()) {
                        override fun handleMessage(msg: Message) {
                            runCatching { continuation.resume(msg) }
                            runCatching { context.unbindService(connection) }
                        }
                    })
                    try {
                        Messenger(service).send(message)
                    } catch (e: Exception) {
                        runCatching { continuation.resumeWithException(e) }
                        runCatching { context.unbindService(connection) }
                    }
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    runCatching { continuation.resumeWithException(RuntimeException("Disconnected")) }
                }
            }
            val connected = context.bindService(Intent(context, SignInConfigurationService::class.java), connection, BIND_AUTO_CREATE or BIND_ABOVE_CLIENT)
            if (!connected) {
                runCatching { continuation.resumeWithException(RuntimeException("Connection failed")) }
                runCatching { context.unbindService(connection) }
            }
        }

        suspend fun getDefaultAccount(context: Context, packageName: String): Account? {
            return singleRequest(context, Message.obtain().apply {
                what = MSG_GET_DEFAULT_ACCOUNT
                data = bundleOf(
                    MSG_DATA_PACKAGE_NAME to packageName
                )
            }).data?.getParcelable(MSG_DATA_ACCOUNT)
        }

        internal suspend fun takeOptions(
            context: Context, packageName: String, account: Account
        ): List<GoogleSignInOptions> {
            val result = singleRequest(context, Message.obtain().apply {
                what = MSG_TAKE_ACCOUNT_OPTIONS
                data = bundleOf(MSG_DATA_PACKAGE_NAME to packageName, MSG_DATA_ACCOUNT to account)
            })
            return result.data.getStringArray(MSG_DATA_SIGN_IN_OPTIONS).orEmpty().mapNotNull {
                try {
                    GoogleSignInOptions.fromJson(it)
                } catch (_: org.json.JSONException) {
                    null
                }
            }
        }

        internal suspend fun clearPackage(context: Context, packageName: String) {
            singleRequest(context, Message.obtain().apply {
                what = MSG_CLEAR_PACKAGE
                data = bundleOf(MSG_DATA_PACKAGE_NAME to packageName)
            })
        }

        suspend fun setAuthInfo(context: Context, packageName: String, account: Account?, optionsJson: String?) {
            singleRequest(context, Message.obtain().apply {
                what = MSG_SET_DEFAULT_SIGN_IN_INFO
                data = bundleOf(
                    MSG_DATA_PACKAGE_NAME to packageName,
                    MSG_DATA_ACCOUNT to account,
                    MSG_DATA_SIGN_IN_OPTIONS to optionsJson
                )
            })
        }

    }
}
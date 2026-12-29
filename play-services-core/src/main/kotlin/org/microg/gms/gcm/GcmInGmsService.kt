/**
 * SPDX-FileCopyrightText: 2025 microG Project Team
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.gcm

import android.accounts.Account
import android.accounts.AccountManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.util.Log
import androidx.core.app.PendingIntentCompat
import androidx.legacy.content.WakefulBroadcastReceiver
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.microg.gms.auth.AuthConstants
import org.microg.gms.auth.AuthManager
import org.microg.gms.auth.AuthPrefs
import org.microg.gms.checkin.LastCheckinInfo
import org.microg.gms.common.Constants
import org.microg.gms.common.ForegroundServiceContext
import org.microg.gms.gcm.registeration.ChimeGmsRegistrationHelper
import org.microg.gms.profile.ProfileManager

private const val TAG = "GcmInGmsService"

private const val KEY_GCM_REG_SENDER = "sender"
private const val KEY_GCM_REG_TIME = "reg_time"
private const val KEY_GCM_REG_ACCOUNT_LIST = "accountList"

private const val GMS_GCM_REGISTER_SCOPE = "GCM"
private const val GMS_GCM_REGISTER_SENDER = "745476177629"
private const val GCM_GROUP_SENDER = "google.com"
private const val GCM_GMS_REG_REFRESH_S = 604800L
private const val GMS_GCM_OAUTH_SERVICE = "oauth2:https://www.googleapis.com/auth/gcm"

class GcmInGmsService : LifecycleService() {
    private val registrationLock = Mutex()
    private var sp: SharedPreferences? = null
    private var accountManager: AccountManager? = null
    private val chimeGmsRegistrationHelper by lazy { ChimeGmsRegistrationHelper(this) }

    override fun onCreate() {
        super.onCreate()
        ProfileManager.ensureInitialized(this)
        sp = getSharedPreferences("com.google.android.gcm", MODE_PRIVATE) ?: throw RuntimeException("sp get error")
        accountManager = getSystemService(ACCOUNT_SERVICE) as AccountManager? ?: throw RuntimeException("accountManager is null")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent != null) {
            ForegroundServiceContext.completeForegroundService(this, intent, TAG)
            Log.d(TAG, "onStartCommand")
            lifecycleScope.launchWhenStarted {
                if (checkGcmStatus()) {
                    handleIntent(intent)
                } else {
                    val intent = Intent(ACTION_GCM_RECONNECT).apply {
                        setPackage(BuildConfig.APPLICATION_ID)
                    }
                    sendBroadcast(intent)
                }
            }
        }
        return super.onStartCommand(intent, flags, startId)
    }

    private fun checkGcmStatus(): Boolean {
        if (McsService.isLoggedIn(this)) {
            Log.d(TAG, "checkGcmStatus: gcm isConnected")
            return true
        }
        Log.d(TAG, "checkGcmStatus: gcm need reconnect")
        return false
    }

    private suspend fun handleIntent(intent: Intent) {
        val action = intent.action
        val registered = registrationLock.withLock {
            if (!needsRegistration()) return@withLock true
            try {
                registerGcmInGms()
            } catch (e: CancellationException) {
                throw e
            } catch (_: RuntimeException) {
                Log.w(TAG, "Account messaging registration unavailable")
                false
            }
        }
        if (!registered) return
        when (action) {
            GcmConstants.ACTION_C2DM_RECEIVE -> {
                // Continue the original delivery after refresh; never rebroadcast the registration trigger.
                val message = Intent(ACTION_GCM_MESSAGE_RECEIVE).setPackage(BuildConfig.APPLICATION_ID)
                sendOrderedBroadcast(message.putExtras(intent), null)
            }
            ACTION_GCM_REGISTER_ALL_ACCOUNTS,
            ACTION_GCM_CONNECTED -> {
                updateLocalAccountGroups()
            }
            ACTION_GCM_REGISTER_ACCOUNT -> {
                val accountName = intent.getStringExtra(KEY_GCM_REGISTER_ACCOUNT_NAME) ?: return
                Log.d(TAG, "GCM groups update for single account")
                val account = accountManager?.getAccountsByType(AuthConstants.DEFAULT_ACCOUNT_TYPE)?.find { it.name == accountName } ?: return
                updateLocalAccountGroups(account)
            }
        }
    }

    private suspend fun updateGroupsWithAccount(account: Account, regId: String) {
        Log.d(TAG, "updateGroupsWithAccount: start")
        val authManager = AuthManager(this, account.name, Constants.GMS_PACKAGE_NAME, GMS_GCM_OAUTH_SERVICE).apply {
            setItCaveatTypes("2")
        }
        val authsToken = runCatching { withContext(Dispatchers.IO) { authManager.requestAuth(true) }.parseAuthsToken() }.getOrNull() ?: return
        val extras = Bundle().apply {
            putString(GcmConstants.EXTRA_ACCOUNT_NAME, account.name)
            putString(GcmConstants.EXTRA_REG_ID, regId)
            putString(GcmConstants.EXTRA_AUTHS_TOKEN, authsToken)
            putString(GcmConstants.EXTRA_SEND_TO, GCM_GROUP_SENDER)
            putString(GcmConstants.EXTRA_SEND_FROM, GCM_GROUP_SENDER)
            putString(GcmConstants.EXTRA_MESSAGE_ID, "${System.currentTimeMillis() / 1000}-0")
        }
        Log.d(TAG, "updateGroupsWithAccount: sending group update")
        val intent = Intent(GcmConstants.ACTION_GCM_SEND).apply {
            setPackage(BuildConfig.APPLICATION_ID)
            putExtras(extras)
            putExtra(GcmConstants.EXTRA_APP, Intent().apply { setPackage(BuildConfig.APPLICATION_ID) }.let { PendingIntentCompat.getBroadcast(this@GcmInGmsService, 0, it, 0, false) })
        }.also {
            it.putExtra(GcmConstants.EXTRA_MESSENGER, Messenger(object : Handler(Looper.getMainLooper()) {
                override fun handleMessage(msg: Message) {
                    if (Binder.getCallingUid() == Process.myUid()) {
                        val history = sp?.getString(KEY_GCM_REG_ACCOUNT_LIST, "")
                        if (history?.contains(account.name) == true) {
                            Log.d(TAG, "updateGroupsWithAccount handleMessage: account already recorded")
                            return
                        }
                        val saveStr = if (history.isNullOrEmpty()) account.name else "${account.name}/$history"
                        sp?.edit()?.putString(KEY_GCM_REG_ACCOUNT_LIST, saveStr)?.apply()
                        Log.d(TAG, "updateGroupsWithAccount handleMessage: account recorded")
                    }
                }
            }))
        }
        sendOrderedBroadcast(intent, null)
    }

    private suspend fun updateLocalAccountGroups(account: Account? = null) {
        Log.d(TAG, "GMS already registered, start updateLocalAccount")
        val regId = sp?.getString(KEY_GCM_REG_ID, null) ?: return
        val accounts = chimeGmsRegistrationHelper.handleRegistration(regId)
        if (accounts.isNotEmpty()) {
            Log.d(TAG, "updateLocalAccountGroups: handleRegistration done")
            accounts.forEach { updateGroupsWithAccount(it, regId) }
            return
        }
        val localGoogleAccounts = accountManager?.getAccountsByType(AuthConstants.DEFAULT_ACCOUNT_TYPE) ?: return
        val accountList = sp?.getString(KEY_GCM_REG_ACCOUNT_LIST, null)
        if (account != null && accountList?.contains(account.name) != true) {
            Log.d(TAG, "updateLocalAccountGroups: single account")
            updateGroupsWithAccount(account, regId)
            return
        }
        val needRegisterAccounts = if (accountList == null) localGoogleAccounts.toList() else localGoogleAccounts.filter { !accountList.contains(it.name) }
        Log.d(TAG, "updateLocalAccountGroups: accounts to register: ${needRegisterAccounts.size}")
        if (needRegisterAccounts.isEmpty()) return
        needRegisterAccounts.forEach { updateGroupsWithAccount(it, regId) }
    }

    private suspend fun registerGcmInGms(): Boolean = withContext(Dispatchers.IO) {
        val context = this@GcmInGmsService
        val checkin = LastCheckinInfo.read(context)
        val request = RegisterRequest().build(context)
            .checkin(checkin)
            .app(Constants.GMS_PACKAGE_NAME, Constants.GMS_PACKAGE_SIGNATURE_SHA1, BuildConfig.VERSION_CODE)
            .sender(GMS_GCM_REGISTER_SENDER)
            .extraParam("scope", GMS_GCM_REGISTER_SCOPE)
        val regId = InternalRegistration.ACCOUNT.register(context, request) ?: return@withContext false
        val stored = requireNotNull(sp).edit()
            .putLong(KEY_GCM_ANDROID_ID, checkin.androidId)
            .putString(KEY_GCM_REG_ID, regId)
            .putString(KEY_GCM_REG_SENDER, GMS_GCM_REGISTER_SENDER)
            .putLong(KEY_GCM_REG_TIME, System.currentTimeMillis())
            .remove(KEY_GCM_REG_ACCOUNT_LIST)
            .commit()
        if (stored) chimeGmsRegistrationHelper.resetAllData()
        stored
    }

    private fun needsRegistration(): Boolean {
        val targetId = LastCheckinInfo.read(this).androidId
        val regSender = sp?.getString(KEY_GCM_REG_SENDER, null)
        val regId = sp?.getString(KEY_GCM_REG_ID, null)
        val androidId = sp?.getLong(KEY_GCM_ANDROID_ID, 0)
        val regTime = sp?.getLong(KEY_GCM_REG_TIME, 0) ?: 0L
        val age = System.currentTimeMillis() - regTime
        return targetId == 0L || targetId != androidId || regSender != GMS_GCM_REGISTER_SENDER ||
            regId.isNullOrBlank() || age !in 0 until GCM_GMS_REG_REFRESH_S * 1000
    }
}

class GcmRegistrationReceiver : WakefulBroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val shouldReceiveTwoStepVerification = AuthPrefs.shouldReceiveTwoStepVerification(context)
        val allowedFindDevicesRequest = AuthPrefs.allowedFindDevices(context)
        if (!shouldReceiveTwoStepVerification && !allowedFindDevicesRequest) {
            Log.d(TAG, "GcmRegistrationReceiver onReceive: <Two-Step> Switch not allowed & <Find-Device> Switch not allowed")
            return
        }
        Log.d(TAG, "GcmRegistrationReceiver onReceive: starting service")
        val callIntent = Intent(context, GcmInGmsService::class.java)
        callIntent.action = intent.action
        if (ACTION_GCM_REGISTER_ACCOUNT == intent.action || GcmConstants.ACTION_C2DM_RECEIVE == intent.action) {
            callIntent.putExtras(intent.extras!!)
        }
        ForegroundServiceContext(context).startService(callIntent)
    }
}

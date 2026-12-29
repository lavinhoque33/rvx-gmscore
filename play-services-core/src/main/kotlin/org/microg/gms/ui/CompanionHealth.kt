/*
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */
package org.microg.gms.ui

import android.accounts.AccountManager
import android.app.ActivityManager
import android.content.Context
import android.os.Build.VERSION.SDK_INT
import android.os.PowerManager
import com.google.android.gms.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.microg.gms.auth.AuthConstants
import org.microg.gms.checkin.getCheckinServiceInfo
import org.microg.gms.gcm.GcmPrefs
import org.microg.gms.gcm.getGcmServiceInfo

internal enum class PowerState(val label: Int) {
    RESTRICTED(R.string.rvx_power_restricted), OPTIMIZED(R.string.rvx_power_optimized),
    EXEMPT(R.string.rvx_power_exempt), LEGACY(R.string.rvx_power_legacy);

    companion object {
        fun current(context: Context): PowerState {
            if (SDK_INT < 23) return LEGACY
            if (SDK_INT >= 28) {
                val manager = context.getSystemService(ActivityManager::class.java)
                if (manager?.isBackgroundRestricted == true) return RESTRICTED
            }
            val power = context.getSystemService(PowerManager::class.java) ?: return LEGACY
            return if (power.isIgnoringBatteryOptimizations(context.packageName)) EXEMPT else OPTIMIZED
        }
    }
}

internal enum class MessagingState(val label: Int) {
    CHECKIN_OFF(R.string.rvx_disabled_checkin), NOT_REGISTERED(R.string.rvx_checkin_pending),
    DISABLED(R.string.rvx_disabled_push), CONNECTED(R.string.rvx_push_connected),
    DISCONNECTED(R.string.rvx_push_disconnected), UNKNOWN(R.string.rvx_health_unavailable)
}

internal data class CompanionHealth(
    val accounts: Int,
    val registrationEnabled: Boolean,
    val lastRegistration: Long,
    val messaging: MessagingState,
    val power: PowerState,
    val clients: List<RvxClient>
) {
    companion object {
        suspend fun load(context: Context): CompanionHealth = withContext(Dispatchers.IO) {
            val clients = RvxClients.installed(context)
            val accounts = AccountManager.get(context).getAccountsByType(AuthConstants.DEFAULT_ACCOUNT_TYPE).size
            val checkin = getCheckinServiceInfo(context)
            val last = if (checkin.androidId == 0L) 0L else checkin.lastCheckin
            val state = when {
                !checkin.configuration.enabled -> MessagingState.CHECKIN_OFF
                !GcmPrefs.get(context).isEnabled -> MessagingState.DISABLED
                last <= 0 -> MessagingState.NOT_REGISTERED
                else -> when (withTimeoutOrNull(3000) { getGcmServiceInfo(context).connected }) {
                    true -> MessagingState.CONNECTED
                    false -> MessagingState.DISCONNECTED
                    null -> MessagingState.UNKNOWN
                }
            }
            CompanionHealth(accounts, checkin.configuration.enabled, last, state, PowerState.current(context), clients)
        }
    }
}

/*
 * SPDX-FileCopyrightText: 2026 lavin33
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build.VERSION.SDK_INT
import android.provider.Settings
import android.widget.Toast
import androidx.fragment.app.Fragment
import com.google.android.gms.R
import org.microg.gms.gcm.ServiceInfo
import java.text.DateFormat
import java.util.Date

internal fun PackageManager.messagingApp(client: String) = try {
    getApplicationInfo(client, 0)
} catch (_: PackageManager.NameNotFoundException) {
    null
} catch (_: SecurityException) {
    null
}

internal fun Context.messagingTime(timestamp: Long): String = if (timestamp > 0) {
    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(timestamp))
} else {
    getString(R.string.rvx_msg_none)
}

internal fun Context.connectionSummary(info: ServiceInfo): String = when {
    !info.configuration.enabled -> getString(R.string.rvx_msg_disabled)
    !info.connected -> getString(R.string.gcm_network_state_disconnected)
    info.startTimestamp <= 0 -> getString(R.string.rvx_msg_connected)
    else -> getString(R.string.gcm_network_state_connected, messagingTime(info.startTimestamp))
}

internal fun Fragment.openMessagingSettings(app: String, notifications: Boolean, channel: String? = null) {
    if (notifications && SDK_INT >= 26) {
        val action = if (channel == null) {
            Settings.ACTION_APP_NOTIFICATION_SETTINGS
        } else {
            Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS
        }
        val intent = Intent(action).putExtra(Settings.EXTRA_APP_PACKAGE, app)
        if (channel != null) intent.putExtra(Settings.EXTRA_CHANNEL_ID, channel)
        if (launchSettings(intent)) return
    }

    val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", app, null))
    if (!launchSettings(details)) {
        Toast.makeText(requireContext(), R.string.rvx_msg_settings_unavailable, Toast.LENGTH_SHORT).show()
    }
}

private fun Fragment.launchSettings(intent: Intent): Boolean = try {
    startActivity(intent)
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}

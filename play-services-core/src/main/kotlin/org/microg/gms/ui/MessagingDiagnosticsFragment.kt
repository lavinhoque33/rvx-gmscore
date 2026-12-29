/*
 * SPDX-FileCopyrightText: 2026 lavin33
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.ui

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.Build.VERSION.SDK_INT
import android.os.Bundle
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.os.bundleOf
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import com.google.android.gms.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.microg.gms.checkin.CheckinPreferences
import org.microg.gms.gcm.ConnectionHealth
import org.microg.gms.gcm.GcmPrefs
import org.microg.gms.gcm.getGcmServiceInfo

internal fun reconnectBlock(checkin: Boolean, messaging: Boolean, online: Boolean, networkAllowed: Boolean): Int? = when {
    !checkin -> R.string.rvx_msg_checkin
    !messaging -> R.string.rvx_msg_disabled
    !online -> R.string.rvx_msg_offline
    !networkAllowed -> R.string.rvx_msg_network_disabled
    else -> null
}

@Suppress("DEPRECATION")
private fun Context.reconnectBlock(): Int? {
    val prefs = GcmPrefs.get(this)
    val network = (getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).activeNetworkInfo
    return reconnectBlock(CheckinPreferences.isEnabled(this), prefs.isEnabled, network?.isConnected == true,
        prefs.isEnabledFor(network))
}

class MessagingDiagnosticsFragment : PreferenceFragmentCompat() {
    private var refresh: Job? = null
    private var reconnecting = false
    private var blockedChannel: String? = null

    private fun row(key: String) = requireNotNull(findPreference<Preference>(key))

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.preferences_messaging_diagnostics, rootKey)
        row("local_test").setOnPreferenceClickListener {
            postLocalTest()
            true
        }
        row("notifications").setOnPreferenceClickListener {
            openMessagingSettings(requireContext().packageName, true, blockedChannel)
            true
        }
        row("background").setOnPreferenceClickListener {
            openMessagingSettings(requireContext().packageName, false)
            true
        }
        row("reconnect").setOnPreferenceClickListener {
            reconnect()
            true
        }
    }

    override fun onResume() {
        super.onResume()
        updateNotificationStatus()
        val context = requireContext().applicationContext
        refresh = viewLifecycleOwner.lifecycleScope.launch {
            launch { showClients(context) }
            while (isActive) {
                val block = withContext(Dispatchers.IO) { context.reconnectBlock() }
                row("reconnect").apply {
                    isEnabled = block == null && !reconnecting
                    summary = block?.let { getString(it) }
                }
                row("history").summary = withContext(Dispatchers.IO) {
                    ConnectionHealth.history(context).take(12).joinToString("\n") {
                        context.getString(R.string.rvx_msg_event, context.messagingTime(it.time),
                            context.getString(it.label))
                    }.ifEmpty { context.getString(R.string.rvx_msg_none) }
                }
                row("connection").summary = try {
                    context.connectionSummary(getGcmServiceInfo(context))
                } catch (_: TimeoutCancellationException) {
                    context.getString(R.string.rvx_msg_unavailable)
                } catch (_: SecurityException) {
                    context.getString(R.string.rvx_msg_unavailable)
                }
                delay(3000)
            }
        }
    }

    override fun onPause() {
        refresh?.cancel()
        super.onPause()
    }

    private suspend fun showClients(context: Context) {
        val clients = withContext(Dispatchers.IO) { RvxClients.installed(context).filter { it.forRvx } }
        val category = requireNotNull(findPreference<PreferenceCategory>("clients"))
        category.removeAll()
        if (clients.isEmpty()) {
            category.addPreference(Preference(requireContext()).apply {
                setTitle(R.string.rvx_no_clients)
                setSummary(R.string.rvx_setup)
                setIcon(R.drawable.ic_link)
                isSelectable = false
            })
        }
        for (client in clients) {
            category.addPreference(AppIconPreference(requireContext()).apply {
                applicationInfo = client.applicationInfo
                setSummary(if (client.registered) R.string.gcm_registered else R.string.gcm_not_registered)
                setOnPreferenceClickListener {
                    val args = bundleOf("package" to client.packageName)
                    findNavController().navigate(context, R.id.gcmAppFragment, args)
                    true
                }
            })
        }
    }

    private fun reconnect() {
        val context = requireContext().applicationContext
        reconnecting = true
        row("reconnect").isEnabled = false
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    context.reconnectBlock() ?: if (ConnectionHealth.reconnect(context)) {
                        R.string.rvx_msg_requested
                    } else {
                        R.string.rvx_msg_not_requested
                    }
                }
                Toast.makeText(context, result, Toast.LENGTH_LONG).show()
            } finally {
                reconnecting = false
            }
        }
    }

    private fun updateNotificationStatus(): Int? {
        val context = requireContext()
        val manager = NotificationManagerCompat.from(context)
        val result = when {
            SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED -> R.string.rvx_msg_blocked
            !manager.areNotificationsEnabled() -> R.string.rvx_msg_blocked
            SDK_INT >= 26 && manager.getNotificationChannel(TEST_CHANNEL)?.importance ==
                NotificationManager.IMPORTANCE_NONE -> R.string.rvx_msg_channel_blocked
            else -> null
        }
        blockedChannel = TEST_CHANNEL.takeIf { result == R.string.rvx_msg_channel_blocked }
        row("notifications").setSummary(result ?: R.string.rvx_msg_allowed)
        return result
    }

    private fun postLocalTest() {
        val context = requireContext()
        val manager = NotificationManagerCompat.from(context)
        try {
            if (SDK_INT >= 26) {
                val channel = NotificationChannel(TEST_CHANNEL, getString(R.string.rvx_msg_channel),
                    NotificationManager.IMPORTANCE_DEFAULT)
                manager.createNotificationChannel(channel)
            }
            // With target SDK 29, Android controls the permission prompt. Settings also works after denial.
            val blocked = updateNotificationStatus()
            if (blocked != null) {
                Toast.makeText(context, blocked, Toast.LENGTH_LONG).show()
                openMessagingSettings(context.packageName, true, blockedChannel)
                return
            }

            val notification = NotificationCompat.Builder(context, TEST_CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(getString(R.string.rvx_msg_test_title))
                .setContentText(getString(R.string.rvx_msg_test_body))
                .setStyle(NotificationCompat.BigTextStyle().bigText(getString(R.string.rvx_msg_test_body)))
                .setAutoCancel(true)
                .build()
            manager.notify(TEST_CHANNEL, 1, notification)
            Toast.makeText(context, R.string.rvx_msg_posted, Toast.LENGTH_LONG).show()
        } catch (_: SecurityException) {
            Toast.makeText(context, R.string.rvx_msg_test_failed, Toast.LENGTH_LONG).show()
        }
    }

    private companion object {
        const val TEST_CHANNEL = "rvx_local_notification_test"
    }
}

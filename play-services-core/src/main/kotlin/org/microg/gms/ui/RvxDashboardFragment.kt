/*
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */
package org.microg.gms.ui

import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.SQLException
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateUtils
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import com.google.android.gms.BuildConfig
import com.google.android.gms.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.microg.gms.gcm.ACTION_GCM_CONNECTED

class RvxDashboardFragment : PreferenceFragmentCompat() {
    private var loading: Job? = null
    private val connected = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (loading?.isActive != true) refresh()
        }
    }

    private fun row(key: String) = requireNotNull(findPreference<Preference>(key))

    override fun onCreatePreferences(state: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.rvx_dashboard, rootKey)
        val screens = mapOf(
            "accounts" to R.id.accountManagerFragment,
            "registration" to R.id.checkinFragment,
            "push" to R.id.gcmFragment,
            "diagnostics" to R.id.messagingDiagnosticsFragment,
            "updates" to R.id.rvxUpdates,
            "backup" to R.id.rvxBackup,
            "advanced" to R.id.settingsFragment
        )
        for ((key, destination) in screens) {
            row(key).setOnPreferenceClickListener {
                findNavController().navigate(requireContext(), destination)
                true
            }
        }
        row("updates").summary = BuildConfig.VERSION_NAME
        row("health").setOnPreferenceClickListener { refresh(); true }
        row("battery").setOnPreferenceClickListener { showBatteryOptions(); true }
        row("report").setOnPreferenceClickListener { refresh(previewReport = true); true }
    }

    override fun onResume() {
        super.onResume()
        ContextCompat.registerReceiver(requireContext(), connected, IntentFilter(ACTION_GCM_CONNECTED),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        refresh()
    }

    override fun onPause() {
        requireContext().unregisterReceiver(connected)
        loading?.cancel()
        super.onPause()
    }

    private fun refresh(previewReport: Boolean = false) {
        loading?.cancel()
        val app = requireContext().applicationContext
        val header = row("health")
        header.setTitle(R.string.rvx_checking)
        header.setIcon(R.drawable.ic_circle_pending)
        loading = viewLifecycleOwner.lifecycleScope.launch {
            val health = try {
                CompanionHealth.load(app)
            } catch (_: SecurityException) {
                null
            } catch (_: SQLException) {
                null
            }
            if (health == null) {
                header.setIcon(R.drawable.ic_circle_warn)
                header.setTitle(R.string.rvx_health_unavailable)
                header.setSummary(R.string.rvx_health_retry)
                return@launch
            }
            render(health)
            if (previewReport) {
                val report = supportReport(app, health)
                requireContext().buildAlertDialog()
                    .setTitle(R.string.rvx_report)
                    .setMessage(report)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.rvx_share) { _, _ ->
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report)
                        open(Intent.createChooser(send, getString(R.string.rvx_report)))
                    }.show()
            }
        }
    }

    private fun render(health: CompanionHealth) {
        row("health").apply {
            setTitle(health.messaging.label)
            setIcon(when (health.messaging) {
                MessagingState.CONNECTED -> R.drawable.ic_circle_check
                MessagingState.NOT_REGISTERED -> R.drawable.ic_circle_pending
                else -> R.drawable.ic_circle_warn
            })
            summary = getString(R.string.rvx_clients_summary, health.clients.count { it.forRvx },
                health.clients.count { it.registered })
        }
        row("accounts").summary = if (health.accounts == 0) getString(R.string.rvx_no_account)
            else getString(R.string.rvx_accounts_summary, health.accounts)
        row("registration").summary = when {
            !health.registrationEnabled -> getString(R.string.rvx_disabled)
            health.lastRegistration <= 0L -> getString(R.string.checkin_not_registered)
            else -> getString(R.string.rvx_registered_device,
                DateUtils.getRelativeTimeSpanString(health.lastRegistration))
        }
        row("push").setSummary(health.messaging.label)
        row("battery").setSummary(health.power.label)
        val group = requireNotNull(findPreference<PreferenceCategory>("clients"))
        group.removeAll()
        if (health.clients.none { it.forRvx }) {
            group.addPreference(Preference(requireContext()).apply {
                setTitle(R.string.rvx_no_clients)
                setSummary(R.string.rvx_setup)
                setIcon(R.drawable.ic_link)
                isSelectable = false
            })
        }
        for (client in health.clients) {
            group.addPreference(AppIconPreference(requireContext()).apply {
                applicationInfo = client.applicationInfo
                val state = when {
                    !client.forRvx -> getString(R.string.rvx_other_provider, client.provider)
                    !client.applicationInfo.enabled -> getString(R.string.rvx_client_disabled)
                    client.notificationsDenied -> getString(R.string.rvx_push_denied)
                    client.registered -> getString(R.string.rvx_push_registered)
                    else -> getString(R.string.rvx_push_missing)
                }
                summary = getString(R.string.rvx_client_summary, client.packageName, state)
                setOnPreferenceClickListener {
                    if (client.forRvx) {
                        findNavController().navigate(context, R.id.gcmAppFragment,
                            bundleOf("package" to client.packageName))
                    } else {
                        context.buildAlertDialog().setTitle(state).setMessage(R.string.rvx_setup)
                            .setPositiveButton(android.R.string.ok, null).show()
                    }
                    true
                }
            })
        }
    }

    private fun showBatteryOptions() {
        val context = requireContext()
        val state = PowerState.current(context)
        val uri = Uri.fromParts("package", context.packageName, null)
        val dialog = context.buildAlertDialog()
            .setTitle(R.string.rvx_battery)
            .setMessage(getString(R.string.rvx_power_help, getString(state.label)))
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.rvx_android_app_settings) { _, _ ->
                open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri))
            }
        if (state == PowerState.OPTIMIZED) {
            dialog.setPositiveButton(R.string.rvx_power_allow) { _, _ ->
                open(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, uri))
            }
        }
        dialog.show()
    }

    private fun open(intent: Intent) {
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(context, R.string.rvx_no_handler, Toast.LENGTH_LONG).show()
        } catch (e: SecurityException) {
            Toast.makeText(context, R.string.rvx_no_handler, Toast.LENGTH_LONG).show()
        }
    }
}

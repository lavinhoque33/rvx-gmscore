/*
 * SPDX-FileCopyrightText: 2026 microG Project Team
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.ui

import android.accounts.Account
import android.accounts.AccountManager
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.google.android.gms.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.microg.gms.accountaction.AccountHealth
import org.microg.gms.accountsettings.ui.ACTION_MY_ACCOUNT
import org.microg.gms.accountsettings.ui.EXTRA_ACCOUNT_NAME
import org.microg.gms.accountsettings.ui.MainActivity
import org.microg.gms.auth.AuthConstants
import org.microg.gms.auth.login.AccountRepairActivity
import org.microg.gms.auth.login.LoginActivity
import org.microg.gms.people.PeopleManager
import org.microg.gms.location.reporting.ManagedAccountLocationSettings
import org.microg.gms.location.reporting.REPORTING_SETTINGS_CHANGED_ACTION
import org.microg.gms.location.reporting.isTimelineEnabledOnDevice
import org.microg.gms.location.reporting.isTimelineUploadEnabledOnDevice

internal const val ARG_ACCOUNT_DETAILS_NAME = "accountName"

private const val PREF_ACCOUNT_DETAILS_HEADER = "pref_account_details_header"
private const val PREF_ACCOUNT_TIMELINE = "pref_account_timeline"
private const val PREF_ACCOUNT_TIMELINE_UPLOAD = "pref_account_timeline_upload"
private const val PREF_ACCOUNT_TIMELINE_DEVICE_NOTICE = "pref_account_timeline_device_notice"
private const val PREF_ACCOUNT_SYSTEM_SYNC = "pref_account_system_sync"

class AccountDetailsFragment : PreferenceFragmentCompat() {
    private lateinit var account: Account
    private lateinit var timeline: SwitchPreferenceCompat
    private lateinit var timelineUpload: SwitchPreferenceCompat
    private lateinit var deviceNotice: Preference
    private var accountSettings: ManagedAccountLocationSettings? = null
    private var requestId = 0
    private var requestInProgress = false
    private var refreshPending = false
    private var timelineEnabledOnDevice = true
    private var timelineUploadEnabledOnDevice = true
    private val settingsChangedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != REPORTING_SETTINGS_CHANGED_ACTION) return
            if (requestInProgress) {
                refreshPending = true
            } else {
                loadSettings(forceRefresh = false)
            }
        }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.preferences_account_details, rootKey)
        account = Account(
            requireArguments().getString(ARG_ACCOUNT_DETAILS_NAME).orEmpty(),
            AuthConstants.DEFAULT_ACCOUNT_TYPE
        )
        timeline = requireNotNull(findPreference(PREF_ACCOUNT_TIMELINE))
        timelineUpload = requireNotNull(findPreference(PREF_ACCOUNT_TIMELINE_UPLOAD))
        deviceNotice = requireNotNull(findPreference(PREF_ACCOUNT_TIMELINE_DEVICE_NOTICE))

        action("rvx_reauthenticate") {
            val intent = Intent(requireContext(), AccountRepairActivity::class.java)
                .putExtra(LoginActivity.EXTRA_RE_AUTH_ACCOUNT, account)
            if (!open(intent)) message(R.string.rvx_account_unavailable)
        }
        action("rvx_refresh") { refreshProfile(it) }
        action("rvx_manage") { manageAccount() }
        action("rvx_access") { AccountAccess.review(this, account) }
        action("rvx_remove") { confirmRemoval(it) }
        timeline.setOnPreferenceChangeListener { _, newValue ->
            val settings = accountSettings
            if (newValue is Boolean && settings != null) {
                updateSettings(
                    historyEnabled = newValue,
                    reportingEnabled = newValue && settings.reportingEnabled == true,
                    synchronizeHistoryEnabled = true
                )
            }
            false
        }
        timelineUpload.setOnPreferenceChangeListener { _, newValue ->
            val settings = accountSettings
            if (newValue is Boolean && settings != null) {
                updateSettings(
                    historyEnabled = settings.historyEnabled == true,
                    reportingEnabled = newValue,
                    synchronizeHistoryEnabled = false
                )
            }
            false
        }
        findPreference<Preference>(PREF_ACCOUNT_SYSTEM_SYNC)?.setOnPreferenceClickListener {
            startActivity(Intent(Settings.ACTION_SYNC_SETTINGS).apply {
                putExtra(Settings.EXTRA_ACCOUNT_TYPES, arrayOf(AuthConstants.DEFAULT_ACCOUNT_TYPE))
            })
            true
        }
        renderSettings(null, loading = true)
    }

    private fun action(key: String, block: (Preference) -> Unit) {
        requireNotNull(findPreference<Preference>(key)).setOnPreferenceClickListener {
            val manager = AccountManager.get(requireContext())
            if (account in manager.getAccountsByType(AuthConstants.DEFAULT_ACCOUNT_TYPE)) {
                block(it)
            } else {
                findNavController().popBackStack()
            }
            true
        }
    }

    private fun message(text: Int) = Toast.makeText(requireContext(), text, Toast.LENGTH_LONG).show()

    private fun open(intent: Intent): Boolean = try {
        startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private fun manageAccount() {
        if (Build.VERSION.SDK_INT < 21) return offerBrowser()
        val internal = Intent(requireContext(), MainActivity::class.java)
            .setAction(ACTION_MY_ACCOUNT)
            .putExtra(EXTRA_ACCOUNT_NAME, account.name)
        val options = arrayOf(getString(R.string.rvx_account_internal), getString(R.string.rvx_account_browser))
        showAccountDialog(AlertDialog.Builder(requireContext())
            .setTitle(R.string.rvx_account_manage)
            .setItems(options) { _, choice ->
                if (choice != 0 || !open(internal)) offerBrowser()
            }
            .setNegativeButton(android.R.string.cancel, null))
    }

    private fun offerBrowser() {
        showAccountDialog(AlertDialog.Builder(requireContext())
            .setTitle(R.string.rvx_account_browser)
            .setMessage(R.string.rvx_account_browser_note)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val publicPage = Intent(Intent.ACTION_VIEW, Uri.parse("https://myaccount.google.com/"))
                if (!open(publicPage)) message(R.string.rvx_account_unavailable)
            })
    }

    private fun updateHeader() {
        val context = requireContext()
        findPreference<Preference>(PREF_ACCOUNT_DETAILS_HEADER)?.apply {
            val name = PeopleManager.getDisplayName(context, account.name)
            title = if (name.isNullOrBlank()) account.name else "$name\n${account.name}"
            summary = getString(AccountHealth.status(AccountManager.get(context), account))
        }
    }

    private fun refreshProfile(preference: Preference) {
        val context = requireContext().applicationContext
        preference.isEnabled = false
        viewLifecycleOwner.lifecycleScope.launch {
            val refreshed = withContext(Dispatchers.IO) {
                !PeopleManager.loadUserInfo(context, account).isNullOrBlank()
            }
            preference.isEnabled = true
            updateHeader()
            message(if (refreshed) R.string.rvx_account_refreshed else R.string.rvx_account_refresh_failed)
        }
    }

    private fun confirmRemoval(preference: Preference) {
        val manager = AccountManager.get(requireContext())
        showAccountDialog(AlertDialog.Builder(requireContext())
            .setTitle(R.string.rvx_account_remove)
            .setMessage(getString(R.string.rvx_account_remove_explain, account.name))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.rvx_account_remove) { _, _ ->
                preference.isEnabled = false
                viewLifecycleOwner.lifecycleScope.launch {
                    val removed = withContext(Dispatchers.IO) {
                        @Suppress("DEPRECATION")
                        runCatching { manager.removeAccount(account, null, null).result }.getOrDefault(false)
                    }
                    preference.isEnabled = true
                    if (removed) {
                        findNavController().popBackStack()
                    } else {
                        message(R.string.rvx_account_remove_failed)
                    }
                }
            })
    }

    override fun onResume() {
        super.onResume()
        if (!AccountManager.get(requireContext())
                .getAccountsByType(AuthConstants.DEFAULT_ACCOUNT_TYPE)
                .contains(account)) {
            findNavController().popBackStack()
            return
        }
        updateHeader()
        timelineEnabledOnDevice = isTimelineEnabledOnDevice(requireContext())
        timelineUploadEnabledOnDevice = isTimelineUploadEnabledOnDevice(requireContext())
        loadSettings(forceRefresh = true)
    }

    override fun onStart() {
        super.onStart()
        ContextCompat.registerReceiver(
            requireContext(),
            settingsChangedReceiver,
            IntentFilter(REPORTING_SETTINGS_CHANGED_ACTION),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onStop() {
        requireContext().unregisterReceiver(settingsChangedReceiver)
        super.onStop()
    }

    private fun loadSettings(forceRefresh: Boolean) {
        val context = requireContext().applicationContext
        val currentRequestId = ++requestId
        requestInProgress = true
        renderSettings(accountSettings, loading = true)
        viewLifecycleOwner.lifecycleScope.launch {
            val settings = AccountLocationSettingsService.fetchSettings(
                context,
                account,
                forceRefresh = forceRefresh
            )
            if (currentRequestId != requestId) return@launch
            requestInProgress = false
            accountSettings = settings
            renderSettings(settings, loading = false)
            refreshIfPending()
        }
    }

    private fun updateSettings(
        historyEnabled: Boolean,
        reportingEnabled: Boolean,
        synchronizeHistoryEnabled: Boolean
    ) {
        val context = requireContext().applicationContext
        val currentRequestId = ++requestId
        requestInProgress = true
        renderSettings(accountSettings, loading = true)
        viewLifecycleOwner.lifecycleScope.launch {
            val result = AccountLocationSettingsService.updateSettings(
                context,
                account,
                historyEnabled,
                reportingEnabled,
                synchronizeHistoryEnabled
            )
            if (currentRequestId != requestId) return@launch
            requestInProgress = false
            result.settings?.let { accountSettings = it }
            renderSettings(accountSettings, loading = false)
            if (!result.success) {
                Toast.makeText(
                    requireContext(),
                    R.string.pref_account_timeline_update_failed,
                    Toast.LENGTH_LONG
                ).show()
            }
            refreshIfPending()
        }
    }

    private fun refreshIfPending() {
        if (!refreshPending) return
        refreshPending = false
        loadSettings(forceRefresh = false)
    }

    private fun renderSettings(settings: ManagedAccountLocationSettings?, loading: Boolean) {
        val restricted = settings?.userRestriction?.let { it != 0 } == true
        val historyKnown = settings?.historyEnabled != null
        val canDisableUpload = settings?.reportingEnabled == true
        val canEnableUpload = settings?.historyEnabled == true && !restricted
        timeline.isChecked = settings?.timelineEnabled == true
        timelineUpload.isChecked = settings?.reportingEnabled == true
        timeline.isEnabled = !loading && historyKnown && !restricted
        timelineUpload.isEnabled = !loading && settings != null &&
                (canDisableUpload || canEnableUpload)
        timeline.summary = when {
            loading -> getString(R.string.pref_account_timeline_loading)
            !historyKnown -> getString(R.string.pref_account_timeline_unavailable)
            restricted -> getString(R.string.pref_account_timeline_restricted)
            else -> getString(R.string.pref_account_timeline_summary)
        }
        timelineUpload.summary = when {
            loading -> getString(R.string.pref_account_timeline_loading)
            !historyKnown -> getString(R.string.pref_account_timeline_unavailable)
            restricted && !canDisableUpload -> getString(R.string.pref_account_timeline_restricted)
            else -> getString(R.string.pref_account_timeline_upload_summary)
        }
        deviceNotice.isVisible = !timelineEnabledOnDevice || !timelineUploadEnabledOnDevice
        deviceNotice.summary = when {
            !timelineEnabledOnDevice -> getString(R.string.pref_account_timeline_disabled_on_device)
            !timelineUploadEnabledOnDevice -> getString(R.string.pref_account_timeline_upload_disabled_on_device)
            else -> null
        }
    }
}

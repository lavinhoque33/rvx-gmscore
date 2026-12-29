/*
 * SPDX-FileCopyrightText: 2020, microG Project Team
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.ui

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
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
import org.microg.gms.gcm.GcmDatabase
import org.microg.gms.gcm.GcmPrefs
import org.microg.gms.gcm.getGcmServiceInfo

class PushNotificationFragment : PreferenceFragmentCompat() {
    private lateinit var switchBarPreference: SwitchBarPreference
    private lateinit var pushStatusCategory: PreferenceCategory
    private lateinit var pushStatus: Preference
    private lateinit var pushApps: PreferenceCategory
    private lateinit var pushAppsAll: Preference
    private lateinit var pushAppsNone: Preference
    private var refresh: Job? = null

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.preferences_push_notifications, rootKey)
        switchBarPreference = requireNotNull(findPreference<SwitchBarPreference>("pref_push_enabled"))
        pushStatusCategory = requireNotNull(findPreference<PreferenceCategory>("prefcat_push_status"))
        pushStatus = requireNotNull(findPreference<Preference>("pref_push_status"))
        pushApps = requireNotNull(findPreference<PreferenceCategory>("prefcat_push_apps"))
        pushAppsAll = requireNotNull(findPreference<Preference>("pref_push_apps_all"))
        pushAppsNone = requireNotNull(findPreference<Preference>("pref_push_apps_none"))
        pushAppsAll.setOnPreferenceClickListener {
            findNavController().navigate(requireContext(), R.id.openAllGcmApps)
            true
        }
        requireNotNull(findPreference<Preference>("messaging_diagnostics")).setOnPreferenceClickListener {
            findNavController().navigate(requireContext(), R.id.messagingDiagnosticsFragment)
            true
        }
        switchBarPreference.setOnPreferenceChangeListener { _, newValue ->
            GcmPrefs.setEnabled(requireContext(), newValue as Boolean)
            true
        }
    }

    override fun onResume() {
        super.onResume()
        val context = requireContext().applicationContext
        switchBarPreference.isEnabled = CheckinPreferences.isEnabled(context)
        switchBarPreference.isChecked = GcmPrefs.get(context).isEnabled
        refresh = viewLifecycleOwner.lifecycleScope.launch {
            launch { updateContent(context) }
            while (isActive) {
                try {
                    val info = getGcmServiceInfo(context)
                    if (!isActive) break
                    switchBarPreference.isChecked = info.configuration.enabled
                    pushStatusCategory.isVisible = info.configuration.enabled
                    pushStatus.summary = context.connectionSummary(info)
                } catch (_: TimeoutCancellationException) {
                    pushStatus.setSummary(R.string.rvx_msg_unavailable)
                }
                delay(1000)
            }
        }
    }

    override fun onPause() {
        refresh?.cancel()
        super.onPause()
    }

    private suspend fun updateContent(context: Context) {
        val (apps, showAll) = withContext(Dispatchers.IO) {
            val clients = RvxClients.installed(context).filter { it.forRvx }
            val byPackage = linkedMapOf<String, ApplicationInfo>()
            for (client in clients) byPackage[client.packageName] = client.applicationInfo

            val recent = GcmDatabase(context).use { it.appList }.sortedByDescending { it.lastMessageTimestamp }
            for (app in recent) {
                if (byPackage.size >= 3) break
                if (app.packageName in byPackage) continue
                val info = context.packageManager.messagingApp(app.packageName) ?: continue
                byPackage[app.packageName] = info
            }
            byPackage.values to recent.any { it.packageName !in byPackage }
        }
        pushApps.removeAll()
        for ((index, info) in apps.withIndex()) {
            pushApps.addPreference(AppIconPreference(requireContext()).apply {
                order = index
                applicationInfo = info
                setOnPreferenceClickListener {
                    val args = bundleOf("package" to info.packageName)
                    findNavController().navigate(requireContext(), R.id.openGcmAppDetails, args)
                    true
                }
            })
        }
        if (showAll) {
            pushAppsAll.order = apps.size
            pushApps.addPreference(pushAppsAll)
        } else if (apps.isEmpty()) {
            pushApps.addPreference(pushAppsNone)
        }
    }

    init {
        setHasOptionsMenu(true)
    }

    override fun onCreateOptionsMenu(menu: Menu, inflater: MenuInflater) {
        menu.add(0, MENU_ADVANCED, 0, org.microg.gms.base.core.R.string.menu_advanced)
        super.onCreateOptionsMenu(menu, inflater)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            MENU_ADVANCED -> {
                findNavController().navigate(requireContext(), R.id.openGcmAdvancedSettings)
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    companion object {
        private const val MENU_ADVANCED = Menu.FIRST
    }
}

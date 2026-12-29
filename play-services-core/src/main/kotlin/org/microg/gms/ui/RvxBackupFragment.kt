/*
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */
package org.microg.gms.ui

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.google.android.gms.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.microg.gms.gcm.GcmPrefs
import org.microg.gms.gcm.ServiceConfiguration
import org.microg.gms.update.UpdatePreferences
import java.io.IOException

class RvxBackupFragment : PreferenceFragmentCompat() {
    private val create = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) save(uri)
    }
    private val open = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) preview(uri)
    }

    override fun onCreatePreferences(state: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.rvx_backup, rootKey)
        action("export") { create.launch("rvx-gmscore-settings.txt") }
        action("import") { open.launch(arrayOf("text/plain", "application/octet-stream")) }
    }

    private fun action(key: String, launch: () -> Unit) {
        requireNotNull(findPreference<Preference>(key)).setOnPreferenceClickListener {
            try {
                launch()
            } catch (e: ActivityNotFoundException) {
                message(R.string.rvx_no_handler)
            }
            true
        }
    }

    private fun message(text: Int) = Toast.makeText(requireContext(), text, Toast.LENGTH_LONG).show()

    private fun <T> runOperation(failure: Int, operation: (Context) -> T, complete: (T) -> Unit) {
        val app = requireContext().applicationContext
        val screen = preferenceScreen
        viewLifecycleOwner.lifecycleScope.launch {
            screen.isEnabled = false
            try {
                val result = withContext(Dispatchers.IO) { operation(app) }
                complete(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                message(failure)
            } catch (e: RuntimeException) {
                // Document providers can revoke access or reject the requested operation.
                message(failure)
            } finally {
                screen.isEnabled = true
            }
        }
    }

    private fun save(uri: Uri) = runOperation(R.string.rvx_backup_save_error, { app ->
        require(uri.scheme == ContentResolver.SCHEME_CONTENT)
        val prefs = GcmPrefs.get(app)
        val settings = PortableSettings(
            UpdatePreferences.automatic(app), UpdatePreferences.preview(app), prefs.confirmNewApps,
            prefs.networkMobile, prefs.networkWifi, prefs.networkRoaming, prefs.networkOther
        )
        val output = app.contentResolver.openOutputStream(uri, "wt") ?: throw IOException()
        output.use { it.write(settings.encode().toByteArray()) }
    }) { message(R.string.rvx_backup_saved) }

    private fun preview(uri: Uri) = runOperation(R.string.rvx_backup_invalid, { app ->
        require(uri.scheme == ContentResolver.SCHEME_CONTENT)
        val intervals = app.resources.getStringArray(R.array.gcm_network_config_values).map { it.toInt() }.toSet()
        val input = app.contentResolver.openInputStream(uri) ?: throw IOException()
        val settings = input.use { PortableSettings.read(it, intervals) }
        if (settings.automatic && !UpdatePreferences.supportsAutomatic(app)) settings.copy(automatic = false)
        else settings
    }) { settings ->
        fun toggle(enabled: Boolean) = getString(if (enabled) R.string.rvx_backup_on else R.string.rvx_disabled)
        fun interval(value: Int) = when (value) {
            -1 -> getString(R.string.rvx_disabled)
            0 -> getString(R.string.rvx_backup_auto)
            else -> getString(R.string.rvx_backup_minutes, value)
        }
        val summary = getString(R.string.rvx_backup_review, toggle(settings.automatic), toggle(settings.preview),
            toggle(settings.confirmNewApps), interval(settings.mobile), interval(settings.wifi),
            interval(settings.roaming), interval(settings.other))
        requireContext().buildAlertDialog()
            .setTitle(R.string.rvx_backup_confirm)
            .setMessage(summary)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.rvx_backup_restore) { _, _ -> restore(settings) }
            .show()
    }

    private fun restore(settings: PortableSettings) = runOperation(R.string.rvx_backup_restore_error, { app ->
        val current = GcmPrefs.get(app)
        GcmPrefs.write(app, ServiceConfiguration(current.isEnabled, settings.confirmNewApps, settings.mobile,
            settings.wifi, settings.roaming, settings.other))
        UpdatePreferences.configure(app, settings.automatic, settings.preview)
    }) { message(R.string.rvx_backup_restored) }
}

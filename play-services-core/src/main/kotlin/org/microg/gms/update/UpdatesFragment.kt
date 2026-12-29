/*
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */

@file:Suppress("DEPRECATION")

package org.microg.gms.update

import android.app.Activity
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build.VERSION.SDK_INT
import android.os.Bundle
import android.provider.Settings
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.FileProvider
import androidx.core.content.getSystemService
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.google.android.gms.BuildConfig
import com.google.android.gms.R
import kotlinx.coroutines.launch

private const val APK_TYPE = "application/vnd.android.package-archive"

class UpdatesFragment : PreferenceFragmentCompat() {
    private val model by lazy { ViewModelProvider(this)[UpdatesModel::class.java] }
    private lateinit var automatic: SwitchPreferenceCompat
    private lateinit var preview: SwitchPreferenceCompat
    private lateinit var check: Preference
    private lateinit var notifications: Preference
    private lateinit var notes: Preference
    private lateinit var action: Preference
    private lateinit var skip: Preference
    private lateinit var later: Preference

    private val save = registerForActivityResult(ActivityResultContracts.CreateDocument(APK_TYPE)) { uri ->
        if (uri != null) model.save(uri)
    }
    private val install = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) model.message(R.string.rvx_updates_not_installed)
    }

    private fun row(title: Int, icon: Int, toggle: Boolean = false, click: (() -> Unit)? = null): Preference {
        val context = preferenceManager.context
        val item = if (toggle) SwitchPreferenceCompat(context) else Preference(context)
        item.setTitle(title)
        item.setIcon(icon)
        item.isPersistent = false
        if (click != null) item.setOnPreferenceClickListener { click(); true }
        else item.isSelectable = toggle
        preferenceScreen.addPreference(item)
        return item
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(preferenceManager.context)
        row(R.string.rvx_updates_version, R.drawable.ic_certificate).summary = BuildConfig.VERSION_NAME
        automatic = row(R.string.rvx_updates_daily, R.drawable.ic_cloud_bell, true) as SwitchPreferenceCompat
        automatic.setSummary(when {
            !model.official -> R.string.rvx_updates_private
            SDK_INT < 21 -> R.string.rvx_updates_legacy
            else -> R.string.rvx_updates_daily_info
        })
        automatic.setOnPreferenceChangeListener { _, enabled ->
            UpdatePreferences.configure(requireContext(), enabled as Boolean, preview.isChecked)
            render(model.state.value)
            true
        }
        notifications = row(R.string.rvx_updates_notifications, R.drawable.ic_cloud_bell) {
            launchExternal {
                val context = requireContext()
                val intent = if (SDK_INT >= 26) {
                    val channel = if (NotificationManagerCompat.from(context).areNotificationsEnabled()) {
                        Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS
                    } else {
                        Settings.ACTION_APP_NOTIFICATION_SETTINGS
                    }
                    Intent(channel).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                        .putExtra(Settings.EXTRA_CHANNEL_ID, CHANNEL_ID)
                } else {
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                }
                startActivity(intent)
            }
        }
        preview = row(R.string.rvx_updates_preview, R.drawable.ic_circle_warn, true) as SwitchPreferenceCompat
        preview.setSummary(R.string.rvx_updates_preview_info)
        preview.setOnPreferenceChangeListener { _, enabled ->
            UpdatePreferences.configure(requireContext(), automatic.isChecked, enabled as Boolean)
            model.check()
            true
        }
        check = row(R.string.rvx_updates_check, R.drawable.ic_refresh) { model.check() }
        notes = row(R.string.rvx_updates_notes, R.drawable.ic_check_list) {
            val release = model.state.value.release ?: return@row
            AlertDialog.Builder(requireContext()).setTitle(release.version.name)
                .setMessage(release.notes.ifBlank { getString(R.string.rvx_updates_no_notes) })
                .setPositiveButton(android.R.string.ok, null).show()
        }
        action = row(R.string.rvx_updates_download, R.drawable.ic_circle_check) { requestUpdate() }
        skip = row(R.string.rvx_updates_skip, R.drawable.ic_arrow_right) {
            val version = model.state.value.release?.version?.name ?: return@row
            val skipped = UpdatePreferences.skipped(requireContext(), version)
            UpdatePreferences.skip(requireContext(), if (skipped) null else version)
            render(model.state.value)
        }
        later = row(R.string.rvx_updates_later, R.drawable.ic_circle_pending) {
            val version = model.state.value.release?.version?.name ?: return@row
            UpdatePreferences.later(requireContext(), version)
            render(model.state.value)
        }
        render(model.state.value)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewLifecycleOwner.lifecycleScope.launch { model.state.collect { render(it) } }
    }

    override fun onResume() {
        super.onResume()
        render(model.state.value)
    }

    private fun render(state: UpdateState) {
        val context = requireContext()
        automatic.isChecked = UpdatePreferences.automatic(context)
        automatic.isEnabled = model.official && SDK_INT >= 21 && !state.busy
        preview.isChecked = UpdatePreferences.preview(context)
        preview.isEnabled = !state.busy
        val blocked = SDK_INT >= 26 && context.getSystemService<NotificationManager>()
            ?.getNotificationChannel(CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE
        notifications.isVisible = automatic.isChecked &&
            (blocked || !NotificationManagerCompat.from(context).areNotificationsEnabled())
        check.isEnabled = !state.busy
        check.setSummary(state.status)
        val release = state.release
        notes.isVisible = release != null
        action.isVisible = release != null && model.official
        skip.isVisible = release != null && automatic.isChecked
        later.isVisible = skip.isVisible
        if (release == null) return
        notes.summary = if (release.preview) getString(R.string.rvx_updates_preview_name, release.version.name)
            else release.version.name
        val skipped = UpdatePreferences.skipped(context, release.version.name)
        val deferred = UpdatePreferences.deferred(context, release.version.name)
        skip.setTitle(if (skipped) R.string.rvx_updates_unskip else R.string.rvx_updates_skip)
        later.isEnabled = !deferred
        later.setSummary(if (deferred) R.string.rvx_updates_deferred else R.string.rvx_updates_reminder)
        action.isEnabled = !state.busy
        action.setTitle(when {
            state.verified?.isFile != true -> R.string.rvx_updates_download
            SDK_INT < 24 -> R.string.rvx_updates_save
            SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls() -> R.string.rvx_updates_permission
            else -> R.string.rvx_updates_install
        })
        action.summary = getString(R.string.rvx_updates_asset, release.apk.name,
            android.text.format.Formatter.formatFileSize(context, release.apk.size))
    }

    private fun requestUpdate() {
        val state = model.state.value
        val release = state.release ?: return
        val file = state.verified
        if (file == null || !file.isFile) {
            model.download()
            return
        }
        val context = requireContext()
        launchExternal {
            when {
                SDK_INT < 24 -> save.launch(release.apk.name)
                SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls() -> {
                    model.message(R.string.rvx_updates_permission_info)
                    val packageUri = Uri.parse("package:${context.packageName}")
                    startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, packageUri))
                }
                else -> {
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
                    val intent = Intent(Intent.ACTION_INSTALL_PACKAGE).setDataAndType(uri, APK_TYPE)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).putExtra(Intent.EXTRA_RETURN_RESULT, true)
                    install.launch(intent)
                }
            }
        }
    }

    private inline fun launchExternal(block: () -> Unit) {
        try {
            block()
        } catch (_: IllegalArgumentException) {
            model.message(R.string.rvx_updates_unavailable)
        } catch (_: ActivityNotFoundException) {
            model.message(R.string.rvx_updates_unavailable)
        } catch (_: SecurityException) {
            model.message(R.string.rvx_updates_not_installed)
        }
    }
}

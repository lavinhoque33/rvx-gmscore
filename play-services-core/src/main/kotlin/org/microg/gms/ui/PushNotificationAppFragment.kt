/*
 * SPDX-FileCopyrightText: 2020, microG Project Team
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build.VERSION.SDK_INT
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.TwoStatePreference
import com.google.android.gms.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.microg.gms.auth.AuthDiagnostics
import org.microg.gms.auth.AuthEvent
import org.microg.gms.auth.AuthObservation
import org.microg.gms.auth.AuthSnapshot
import org.microg.gms.gcm.ConnectionHealth
import org.microg.gms.gcm.GcmDatabase
import org.microg.gms.gcm.GcmPrefs
import org.microg.gms.gcm.PushRegisterManager
import java.text.NumberFormat

class PushNotificationAppFragment : PreferenceFragmentCompat() {
    private val client by lazy { requireNotNull(requireArguments().getString("package")) }
    private lateinit var heading: AppHeadingPreference
    private lateinit var wake: TwoStatePreference
    private lateinit var allow: TwoStatePreference
    private var known = false
    private var loading: Job? = null
    private var saving: Job? = null

    private fun row(key: String) = requireNotNull(findPreference<Preference>(key))

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.preferences_push_notifications_app, rootKey)
        heading = requireNotNull(findPreference<AppHeadingPreference>("pref_push_app_heading"))
        wake = requireNotNull(findPreference<TwoStatePreference>("pref_push_app_wake_for_delivery"))
        allow = requireNotNull(findPreference<TwoStatePreference>("pref_push_app_allow_register"))
        row("prefcat_push_app_unregister").isVisible = false
        enableControls(false)

        wake.setOnPreferenceChangeListener { _, value ->
            if (known) {
                save { _, db -> db.setAppWakeForDelivery(client, value as Boolean) }
            } else {
                // Saving a first policy creates an app row. Never silently grant registration this way.
                requireContext().buildAlertDialog()
                    .setTitle(heading.title)
                    .setMessage(R.string.rvx_msg_wake_confirm)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        save { _, db ->
                            if (db.getApp(client) == null) db.noteAppKnown(client, true)
                            db.setAppWakeForDelivery(client, value as Boolean)
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            false
        }
        allow.setOnPreferenceChangeListener { _, value ->
            val enabled = value as Boolean
            save<Boolean>(after = {
                if (it) confirmUnregister(R.string.gcm_unregister_after_deny_message)
            }) { _, db ->
                db.noteAppKnown(client, enabled)
                !enabled && db.getRegistrationsByApp(client).isNotEmpty()
            }
            false
        }
        row("pref_push_app_unregister").setOnPreferenceClickListener {
            confirmUnregister(R.string.gcm_unregister_confirm_message)
            true
        }
        row("notifications").setOnPreferenceClickListener {
            openMessagingSettings(client, true)
            true
        }
        row("background").setOnPreferenceClickListener {
            openMessagingSettings(client, false)
            true
        }
        row("accounts").setOnPreferenceClickListener {
            AccountAccess.review(this, client)
            true
        }
    }

    private fun enableControls(enabled: Boolean) {
        allow.isEnabled = enabled
        wake.isEnabled = enabled && (known || allow.isChecked)
        row("pref_push_app_unregister").isEnabled = enabled
    }

    private fun <T> save(after: (T) -> Unit = {}, action: (Context, GcmDatabase) -> T) {
        val context = requireContext().applicationContext
        loading?.cancel()
        enableControls(false)
        saving = viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                GcmDatabase(context).use { action(context, it) }
            }
            if (isResumed) {
                updateDetails()
                after(result)
            }
        }
    }

    private fun confirmUnregister(message: Int) {
        requireContext().buildAlertDialog()
            .setTitle(getString(R.string.gcm_unregister_confirm_title, heading.title ?: client))
            .setMessage(message)
            .setPositiveButton(android.R.string.yes) { _, _ ->
                save<Boolean>(after = { failed ->
                    if (failed) {
                        Toast.makeText(requireContext(), R.string.gcm_app_error_unregistering, Toast.LENGTH_LONG).show()
                    }
                }) { context, db ->
                    var failed = false
                    for (registration in db.getRegistrationsByApp(client)) {
                        val result = PushRegisterManager.unregister(
                            context, client, registration.signature, null, null
                        )
                        if (result.deleted != client) failed = true
                    }
                    failed
                }
            }
            .setNegativeButton(android.R.string.no, null)
            .show()
    }

    override fun onResume() {
        super.onResume()
        if (saving?.isActive != true) updateDetails()
    }

    private fun updateDetails() {
        val context = requireContext().applicationContext
        loading?.cancel()
        loading = viewLifecycleOwner.lifecycleScope.launch {
            val (app, registrations, ask) = withContext(Dispatchers.IO) {
                GcmDatabase(context).use { db ->
                    val app = db.getApp(client)
                    val ask = app == null && GcmPrefs.get(context).confirmNewApps
                    Triple(app, db.getRegistrationsByApp(client), ask)
                }
            }
            val info = context.packageManager.messagingApp(client)
            val installed = info != null
            heading.applicationInfo = info
            if (!installed) heading.title = client
            heading.isSelectable = installed
            known = app != null
            wake.isChecked = app?.wakeForDelivery ?: true
            allow.isChecked = app?.allowRegister ?: !ask
            wake.setSummary(if (ask) R.string.rvx_msg_wake_wait else R.string.pref_push_app_wake_for_delivery_summary)
            enableControls(true)
            row("prefcat_push_app_unregister").isVisible = registrations.isNotEmpty()
            row("pref_push_app_status").summary = registrationSummary(app, registrations, ask)
            row("traffic").apply {
                isVisible = app != null && app.totalMessageCount > 0
                if (isVisible && app != null) {
                    summary = getString(R.string.gcm_messages_counter, app.totalMessageCount, app.totalMessageBytes)
                }
            }
            row("notifications").isEnabled = installed
            row("background").isEnabled = installed
            row("accounts").isEnabled = installed
            row("notifications").setSummary(notificationPermission(context, installed))

            val health = withContext(Dispatchers.IO) { ConnectionHealth.delivery(context, client) }
            row("received").summary = context.messagingTime(health.received)
            row("dispatch").summary = context.messagingTime(health.dispatched)
            row("failures").summary = NumberFormat.getIntegerInstance().format(health.failures)
            row("last_error").setSummary(health.lastError.takeIf { it != 0 } ?: R.string.rvx_msg_none)
            row("accounts").summary = withContext(Dispatchers.IO) { AccountAccess.summary(context, client) }
            showAuthentication(withContext(Dispatchers.IO) { AuthDiagnostics.read(context, client) })
        }
    }

    private fun showAuthentication(snapshot: AuthSnapshot) {
        val context = requireContext()
        val empty = getString(if (snapshot.available) R.string.rvx_auth_empty else R.string.rvx_auth_unavailable)

        fun describe(observation: AuthObservation): String = getString(
            R.string.rvx_msg_event,
            context.messagingTime(observation.time),
            getString(observation.event.label())
        )

        fun summary(observation: AuthObservation?): String =
            if (snapshot.available && observation != null) describe(observation) else empty

        row("auth_latest").summary = summary(snapshot.latest)
        row("auth_cache").summary = summary(snapshot.cache)
        row("auth_failure").summary = summary(snapshot.failure)
        row("auth_success").summary = if (snapshot.available && snapshot.success > 0) {
            context.messagingTime(snapshot.success)
        } else empty

        row("auth_history").apply {
            isVisible = snapshot.available && snapshot.history.isNotEmpty()
            setOnPreferenceClickListener {
                showAccountDialog(AlertDialog.Builder(context)
                    .setTitle(R.string.rvx_auth_history)
                    .setMessage(snapshot.history.joinToString("\n\n", transform = ::describe))
                    .setPositiveButton(android.R.string.ok, null))
                true
            }
        }
    }

    private fun AuthEvent.label() = when (this) {
        AuthEvent.CACHE_HIT -> R.string.rvx_auth_cache_hit
        AuthEvent.CACHE_EXPIRED -> R.string.rvx_auth_cache_expired
        AuthEvent.CACHE_MISS -> R.string.rvx_auth_cache_miss
        AuthEvent.INVALIDATED -> R.string.rvx_auth_invalidated
        AuthEvent.RENEWED -> R.string.rvx_auth_renewed
        AuthEvent.MISSING_CREDENTIAL -> R.string.rvx_auth_missing_credential
        AuthEvent.ACCOUNT_MISSING -> R.string.rvx_auth_account_missing
        AuthEvent.NOT_VISIBLE -> R.string.rvx_auth_not_visible
        AuthEvent.CONSENT_REQUIRED -> R.string.rvx_auth_consent_required
        AuthEvent.REAUTH_REQUIRED -> R.string.rvx_auth_reauth_required
        AuthEvent.NETWORK_ERROR -> R.string.rvx_auth_network_error
        AuthEvent.SERVICE_UNAVAILABLE -> R.string.rvx_auth_service_unavailable
        AuthEvent.ACCESS_DENIED -> R.string.rvx_auth_access_denied
        AuthEvent.ACCOUNT_DISABLED -> R.string.rvx_auth_account_disabled
        AuthEvent.ACCOUNT_DELETED -> R.string.rvx_auth_account_deleted
        AuthEvent.INVALID_SCOPE -> R.string.rvx_auth_invalid_scope
        AuthEvent.INVALID_REQUEST -> R.string.rvx_auth_invalid_request
        AuthEvent.DEVICE_REQUIRED -> R.string.rvx_auth_device_required
        AuthEvent.UNKNOWN_ERROR -> R.string.rvx_auth_unknown_error
    }

    private fun registrationSummary(
        app: GcmDatabase.App?,
        registrations: List<GcmDatabase.Registration>,
        ask: Boolean
    ): String = buildList {
        if (registrations.isEmpty()) add(getString(R.string.gcm_not_registered))
        for (registration in registrations) {
            if (registration.timestamp > 0) {
                add(getString(R.string.gcm_registered_since, requireContext().messagingTime(registration.timestamp)))
            } else {
                add(getString(R.string.gcm_registered))
            }
        }
        if (ask) add(getString(R.string.rvx_msg_ask))
        if (app?.allowRegister == false) add(getString(R.string.rvx_msg_denied))
        if (app?.hasError() == true) add(getString(R.string.rvx_msg_reg_error))
    }.joinToString("\n")

    private fun notificationPermission(context: Context, installed: Boolean): Int {
        if (!installed) return R.string.gcm_app_not_installed_anymore
        if (SDK_INT < 33) return R.string.rvx_msg_permission_unknown
        val result = context.packageManager.checkPermission(Manifest.permission.POST_NOTIFICATIONS, client)
        return if (result == PackageManager.PERMISSION_GRANTED) {
            R.string.rvx_msg_permission_yes
        } else {
            R.string.rvx_msg_permission_no
        }
    }
}

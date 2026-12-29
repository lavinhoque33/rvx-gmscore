/*
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */
package org.microg.gms.ui

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.google.android.gms.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.microg.gms.auth.AuthDiagnostics
import org.microg.gms.auth.AuthSnapshot
import org.microg.gms.gcm.ConnectionHealth

private val clientVersion = Regex("[0-9]{1,4}(?:\\.[0-9]{1,5}){1,3}")

// Never export a client-supplied label, custom package name or free-form version suffix.
internal fun reportVersion(version: String?): String = version?.takeIf(clientVersion::matches) ?: "unknown"

// Only fixed categories leave the device. Never serialize observations or include their times.
internal fun reportAuth(snapshot: AuthSnapshot): String {
    if (!snapshot.available) return "unavailable"

    val latest = snapshot.latest?.event?.takeIf { it.isAttempt }?.name
    if (latest == null && snapshot.notification == null) return "none recorded"
    val renewal = if (snapshot.success > 0) "recorded" else "none"
    val failure = snapshot.failure?.event?.takeIf { it.isAttempt }?.name ?: "none"
    val blocked = if (snapshot.notification != null) ", past notification=NOTIFICATION_BLOCKED" else ""
    return "latest=${latest ?: "none"}, successful renewal=$renewal, last renewal failure=$failure$blocked"
}

internal suspend fun supportReport(context: Context, health: CompanionHealth): String = withContext(Dispatchers.IO) {
    val abi = if (Build.VERSION.SDK_INT >= 21) Build.SUPPORTED_ABIS.firstOrNull() else Build.CPU_ABI
    val architecture = when (abi) {
        "arm64-v8a", "armeabi-v7a", "x86", "x86_64" -> abi
        else -> "other"
    }
    val events = ConnectionHealth.history(context).take(8)
    buildString {
        appendLine("RVX GmsCore ${BuildConfig.VERSION_NAME}")
        appendLine("Android API ${Build.VERSION.SDK_INT} / $architecture")
        appendLine("Account present: ${health.accounts > 0}")
        appendLine("Registration enabled: ${health.registrationEnabled}; registered: ${health.lastRegistration > 0}")
        appendLine("Messaging: ${health.messaging}; battery: ${health.power}")
        appendLine("Other providers' clients: ${health.clients.count { !it.forRvx }}")
        for (client in health.clients.filter { it.forRvx }) {
            val version = try {
                context.packageManager.getPackageInfo(client.packageName, 0).versionName
            } catch (e: PackageManager.NameNotFoundException) {
                continue
            }
            val delivery = ConnectionHealth.delivery(context, client.packageName)
            appendLine("${client.kind} ${reportVersion(version)}: push registered=${client.registered}, " +
                "permission denied=${client.notificationsDenied}, dispatch failures=${delivery.failures}")
            if (delivery.lastError != 0) appendLine(context.getString(delivery.lastError))
            appendLine("Authentication: ${reportAuth(AuthDiagnostics.read(context, client.packageName))}")
        }
        if (events.isNotEmpty()) appendLine("Recent service events (newest first):")
        events.forEach { appendLine(context.getString(it.label)) }
    }.trimEnd()
}

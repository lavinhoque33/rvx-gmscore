/*
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */
package org.microg.gms.ui

import android.Manifest
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import org.microg.gms.gcm.GcmDatabase

internal data class RvxClient(
    val applicationInfo: ApplicationInfo,
    val provider: String,
    val kind: ClientKind,
    val forRvx: Boolean,
    val registered: Boolean,
    val notificationsDenied: Boolean
) {
    val packageName: String get() = applicationInfo.packageName
}

internal object RvxClients {
    fun installed(context: Context): List<RvxClient> {
        val pm = context.packageManager
        val registrations = GcmDatabase(context).use { it.registeredPackages }
        val clients = mutableListOf<RvxClient>()
        for (app in pm.getInstalledApplications(PackageManager.GET_META_DATA)) {
            val pkg = app.packageName
            if (pkg == context.packageName || pkg == "com.google.android.gms") continue
            val registered = pkg in registrations
            val data = app.metaData
            val selected = data?.getString(ClientIdentity.BROKER_KEY)
            val declared = selected ?: data?.keySet()?.singleOrNull { it.endsWith(ClientIdentity.IDENTITY_SUFFIX) }
                ?.removeSuffix(ClientIdentity.IDENTITY_SUFFIX)
            val original = declared?.let { data?.getString(it + ClientIdentity.IDENTITY_SUFFIX) }
            val client = ClientIdentity.identify(selected, declared, original, registered, context.packageName)
                ?: continue
            val ours = client.provider == context.packageName
            val denied = Build.VERSION.SDK_INT >= 33 &&
                pm.checkPermission(Manifest.permission.POST_NOTIFICATIONS, pkg) != PackageManager.PERMISSION_GRANTED
            clients += RvxClient(app, client.provider, client.kind, ours, ours && registered, denied)
        }
        return clients.sortedWith(compareBy({ !it.forRvx }, { it.kind }, { it.packageName }))
    }
}

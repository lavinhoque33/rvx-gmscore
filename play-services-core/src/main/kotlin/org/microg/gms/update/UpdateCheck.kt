/*
 * SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.update

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build.VERSION.SDK_INT
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.PendingIntentCompat
import androidx.core.content.getSystemService
import com.google.android.gms.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.microg.gms.ui.MainSettingsActivity
import java.util.concurrent.TimeUnit

private const val JOB_ID = 0x5e5e
internal const val CHANNEL_ID = "updates"
private val day = TimeUnit.DAYS.toMillis(1)

internal object UpdatePreferences {
    private fun prefs(context: Context) = context.getSharedPreferences("update_check", Context.MODE_PRIVATE)

    fun supportsAutomatic(context: Context): Boolean = SDK_INT >= 21 && context.installedIdentity().official

    fun automatic(context: Context): Boolean = supportsAutomatic(context) && prefs(context).getBoolean("automatic", true)

    fun preview(context: Context): Boolean = prefs(context).getBoolean("preview", false)

    fun configure(context: Context, automatic: Boolean, preview: Boolean) {
        val edit = prefs(context).edit().putBoolean("automatic", automatic).putBoolean("preview", preview)
        if (!automatic || preview != this.preview(context)) {
            edit.remove("notified_version")
            dismiss(context)
        }
        edit.apply()
        scheduleUpdateCheck(context)
    }

    fun skipped(context: Context, version: String) = prefs(context).getString("skip", null) == version

    fun skip(context: Context, version: String?) {
        prefs(context).edit().putString("skip", version).remove("notified_version").remove("later").apply()
        dismiss(context)
    }

    fun later(context: Context, version: String) {
        prefs(context).edit().putString("later", version).putLong("until", System.currentTimeMillis() + day)
            .remove("notified_version").remove("skip").apply()
        dismiss(context)
    }

    fun deferred(context: Context, version: String): Boolean {
        val prefs = prefs(context)
        return prefs.getString("later", null) == version && System.currentTimeMillis() < prefs.getLong("until", 0)
    }

    fun shouldNotify(context: Context, version: String) = !skipped(context, version) && !deferred(context, version) &&
        prefs(context).getString("notified_version", null) != version

    fun notified(context: Context, version: String) {
        prefs(context).edit().putString("notified_version", version).apply()
    }

    fun dismiss(context: Context) = NotificationManagerCompat.from(context).cancel(CHANNEL_ID, JOB_ID)
}

fun scheduleUpdateCheck(context: Context) {
    if (SDK_INT < 21) return
    val scheduler = context.getSystemService<JobScheduler>() ?: return
    if (!UpdatePreferences.automatic(context)) {
        scheduler.cancel(JOB_ID)
        return
    }
    if (scheduler.allPendingJobs.any { it.id == JOB_ID }) return
    scheduler.schedule(
        JobInfo.Builder(JOB_ID, ComponentName(context, UpdateCheckJobService::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPeriodic(day)
            .setPersisted(true)
            .apply { if (SDK_INT >= 26) setRequiresBatteryNotLow(true) }
            .build()
    )
}

@SuppressLint("MissingPermission") // NotificationManagerCompat checks the app permission below.
private fun Context.notifyUpdate(release: Release) {
    val version = release.version.name
    if (!UpdatePreferences.shouldNotify(this, version)) return
    val notifications = NotificationManagerCompat.from(this)
    if (!notifications.areNotificationsEnabled()) return
    if (SDK_INT >= 26) {
        val channel = NotificationChannel(
            CHANNEL_ID, getString(R.string.update_notification_channel), NotificationManager.IMPORTANCE_DEFAULT
        )
        val manager = getSystemService<NotificationManager>() ?: return
        manager.createNotificationChannel(channel)
        if (manager.getNotificationChannel(CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE) return
    }
    val open = Intent(this, MainSettingsActivity::class.java).putExtra("rvx_open_updates", true)
    val notification = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_cloud_bell)
        .setContentTitle(getString(R.string.update_notification_title))
        .setContentText(getString(R.string.rvx_updates_available, version))
        .setContentIntent(PendingIntentCompat.getActivity(this, JOB_ID, open, PendingIntent.FLAG_UPDATE_CURRENT, false))
        .setAutoCancel(true)
        .build()
    notifications.notify(CHANNEL_ID, JOB_ID, notification)
    UpdatePreferences.notified(this, version)
}

@RequiresApi(21)
class UpdateCheckJobService : JobService() {
    private var running: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        if (!UpdatePreferences.automatic(this)) return false
        val preview = UpdatePreferences.preview(this)
        running = CoroutineScope(Dispatchers.Main).launch {
            try {
                val release = withContext(Dispatchers.IO) { latestRelease(preview) }
                if (release != null && UpdatePreferences.automatic(this@UpdateCheckJobService) &&
                    (!release.preview || UpdatePreferences.preview(this@UpdateCheckJobService))) {
                    notifyUpdate(release)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // An unreachable or malformed feed must not interrupt companion services. Retry next day.
            }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running?.cancel()
        running = null
        return false
    }
}

class UpdateCheckScheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) UpdatePreferences.dismiss(context)
        scheduleUpdateCheck(context)
    }
}

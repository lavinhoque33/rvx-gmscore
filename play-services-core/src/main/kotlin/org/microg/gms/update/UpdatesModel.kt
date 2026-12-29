/*
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.update

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.gms.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

internal data class UpdateState(
    val status: Int = R.string.rvx_updates_manual,
    val busy: Boolean = false,
    val release: Release? = null,
    val verified: File? = null
)

internal class UpdatesModel(private val app: Application) : AndroidViewModel(app) {
    val state = MutableStateFlow(UpdateState())
    val official = app.installedIdentity().official

    init {
        if (UpdatePreferences.automatic(app)) check()
    }

    fun check() {
        val preview = UpdatePreferences.preview(app)
        perform(UpdateState(R.string.rvx_updates_checking, true), R.string.rvx_updates_check_failed) {
            val release = app.latestRelease(preview)
            if (release == null) UpdateState(R.string.rvx_updates_current)
            else UpdateState(R.string.rvx_updates_found, release = release)
        }
    }

    fun download() {
        val release = state.value.release ?: return
        perform(state.value.copy(status = R.string.rvx_updates_downloading, busy = true), R.string.rvx_updates_failed) {
            val verified = app.downloadVerified(release)
            UpdateState(R.string.rvx_updates_verified, release = release, verified = verified)
        }
    }

    fun save(uri: Uri) {
        val current = state.value
        val file = current.verified
        if (file == null || uri.scheme != "content") {
            message(R.string.rvx_updates_save_failed)
            return
        }
        perform(current.copy(status = R.string.rvx_updates_saving, busy = true), R.string.rvx_updates_save_failed) {
            file.inputStream().use { input ->
                val output = app.contentResolver.openOutputStream(uri) ?: throw IOException()
                output.use { input.copyTo(it) }
            }
            current.copy(status = R.string.rvx_updates_saved)
        }
    }

    fun message(status: Int) {
        state.value = state.value.copy(status = status)
    }

    private fun perform(start: UpdateState, failure: Int, block: suspend () -> UpdateState) {
        if (state.value.busy) return
        state.value = start
        viewModelScope.launch {
            state.value = try {
                withContext(Dispatchers.IO) { block() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                start.copy(status = failure, busy = false)
            }
        }
    }
}

/*
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */
package org.microg.gms.gcm

import android.content.Context
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.microg.gms.checkin.LastCheckinInfo
import org.microg.gms.common.Constants
import java.io.IOException

/** Demand-driven only. A failed request never schedules a background retry or blocks another service. */
internal class RegistrationRetry {
    private var nextAttempt = 0L
    private var delay = MIN_DELAY

    fun ready(now: Long) = now >= nextAttempt

    fun failed(now: Long, status: Int, retrySeconds: Long) {
        if (status in 400..499 && status != 408 && status != 429) delay = MAX_DELAY
        val serverDelay = retrySeconds.coerceIn(0L, (Long.MAX_VALUE - now) / 1000L) * 1000L
        nextAttempt = now + maxOf(delay, serverDelay)
        delay = minOf(delay * 2, MAX_DELAY)
    }

    fun succeeded() {
        nextAttempt = 0L
        delay = MIN_DELAY
    }

    private companion object {
        const val MIN_DELAY = 60_000L
        const val MAX_DELAY = 3_600_000L
    }
}

internal fun registrationFailure(response: RegisterResponse?): String {
    if (response == null) return "CONNECTION_ERROR"
    if (response.error.isNullOrBlank()) return "MISSING_REGISTRATION"
    val error = response.error.trim()
    if (error == GcmConstants.ERROR_INVALID_FID) return "INVALID_FID"
    // Only classify the server's wording. Never log its details or assume an authorization decision.
    if (!error.contains("scope", true)) return GcmDatabase.toErrorCategory(error)
    return when {
        error.contains("missing", true) || error.contains("required", true) -> "MISSING_SCOPE"
        error.contains("invalid", true) -> "INVALID_SCOPE"
        error.contains("unsupported", true) || error.contains("not supported", true) -> "UNSUPPORTED_SCOPE"
        else -> "SCOPE_ERROR"
    }
}

// An invalid scope is not fixed by restarting the companion. Persist only timing, not the request or response.
internal fun certificationPaused(now: Long, rejectedAt: Long, retrySeconds: Long): Boolean {
    if (rejectedAt <= 0L || now < rejectedAt) return false
    return (now - rejectedAt) / 1000 < maxOf(86_400L, retrySeconds)
}

internal class RegistrationGate(private val now: () -> Long = SystemClock::elapsedRealtime) {
    private val lock = Mutex()
    private val retry = RegistrationRetry()

    suspend fun attempt(
        failure: (Int, Long, String) -> Unit,
        send: suspend () -> RegisterResponse?
    ): String? = lock.withLock {
        if (!retry.ready(now())) return@withLock null
        val response = try {
            send() ?: return@withLock null // No eligible check-in or permission; no request was sent.
        } catch (_: IOException) {
            null
        }
        val token = response?.token
        if (response == null || token.isNullOrBlank() || response.error != null || response.status != 200) {
            val status = response?.status ?: 0
            val seconds = response?.retrySeconds(System.currentTimeMillis()) ?: -1L
            retry.failed(now(), status, seconds)
            failure(status, seconds, registrationFailure(response))
            return@withLock null
        }
        retry.succeeded()
        token
    }
}

/** These callers use one package identity but different subscriptions. Only account messages need a route. */
internal enum class InternalRegistration(
    private val failure: TransportEvent,
    private val throttle: TransportEvent
) {
    ACCOUNT(TransportEvent.ACCOUNT_REGISTRATION_FAILED, TransportEvent.ACCOUNT_REGISTRATION_THROTTLED),
    CERTIFICATION(TransportEvent.CERT_REGISTRATION_FAILED, TransportEvent.CERT_REGISTRATION_THROTTLED),
    SCREEN_LOCK(TransportEvent.LOCK_REGISTRATION_FAILED, TransportEvent.LOCK_REGISTRATION_THROTTLED);

    private val gate = RegistrationGate()

    fun failureEvent(status: Int, retrySeconds: Long, reason: String): TransportEvent = when {
        this == CERTIFICATION && status == 400 && (reason == "INVALID_SCOPE" || reason == "UNSUPPORTED_SCOPE") ->
            TransportEvent.CERT_SCOPE_REJECTED
        status == 429 || status == 503 || retrySeconds > 0 -> throttle
        else -> failure
    }

    suspend fun register(context: Context, request: RegisterRequest): String? = withContext(Dispatchers.IO) {
        require(request.app == Constants.GMS_PACKAGE_NAME && !request.delete)
        val token = gate.attempt({ status, seconds, category ->
            // Only allowlisted categories, never the response, sender or account.
            Log.w("GmsRegistration", "$name registration failed (HTTP status $status, $category)")
            val event = failureEvent(status, seconds, category)
            if (event == TransportEvent.CERT_SCOPE_REJECTED) {
                context.getSharedPreferences("app_cert_retry", Context.MODE_PRIVATE).edit()
                    .putLong("rejected", System.currentTimeMillis()).putLong("retry", seconds).apply()
            }
            ConnectionHealth.record(context, event)
        }) {
            if (this@InternalRegistration == CERTIFICATION) {
                val prefs = context.getSharedPreferences("app_cert_retry", Context.MODE_PRIVATE)
                val rejected = prefs.getLong("rejected", 0L)
                if (certificationPaused(System.currentTimeMillis(), rejected, prefs.getLong("retry", 0L))) {
                    return@attempt null
                }
                if (rejected != 0L) prefs.edit().clear().apply()
            }
            GcmDatabase(context).use { db ->
                if (this@InternalRegistration == ACCOUNT) ensureAppRegistrationAllowed(context, db, request.app)
                val result = PushRegisterManager.registerInternal(context, db, request) ?: return@attempt null
                if (!request.matches(LastCheckinInfo.read(context))) return@attempt null
                if (this@InternalRegistration == ACCOUNT && !result.token.isNullOrBlank()) {
                    db.noteAppRegistered(request.app, request.appSignature, result.token)
                }
                result
            }
        } ?: return@withContext null
        ConnectionHealth.record(context, TransportEvent.INTERNAL_REGISTERED)
        token
    }

    private fun RegisterRequest.matches(info: LastCheckinInfo) =
        androidId == info.androidId && securityToken == info.securityToken
}

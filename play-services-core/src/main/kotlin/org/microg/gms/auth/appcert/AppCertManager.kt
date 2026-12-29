/*
 * SPDX-FileCopyrightText: 2022 microG Project Team
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.auth.appcert

import android.content.Context
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import com.android.volley.NetworkResponse
import com.android.volley.Request
import com.android.volley.Response
import com.android.volley.VolleyError
import com.android.volley.toolbox.Volley
import com.google.android.gms.BuildConfig
import com.google.android.gms.droidguard.DroidGuardClient
import com.google.android.gms.tasks.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.ByteString.Companion.of
import org.microg.gms.checkin.LastCheckinInfo
import org.microg.gms.common.Constants
import org.microg.gms.gcm.ConnectionHealth
import org.microg.gms.gcm.InternalRegistration
import org.microg.gms.gcm.RegisterRequest
import org.microg.gms.gcm.RegisterResponse
import org.microg.gms.gcm.RegistrationRetry
import org.microg.gms.gcm.TransportEvent
import org.microg.gms.profile.Build
import org.microg.gms.profile.ProfileManager
import org.microg.gms.utils.digest
import org.microg.gms.utils.getCertificates
import org.microg.gms.utils.singleInstanceOf
import org.microg.gms.utils.toBase64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random

class AppCertManager(private val context: Context) {
    private val queue = singleInstanceOf { Volley.newRequestQueue(context.applicationContext) }

    private fun readDeviceKey() {
        try {
            if (context.getFileStreamPath("device_key").exists()) {
                deviceKey = context.openFileInput("device_key").use { DeviceKey.ADAPTER.decode(it) }
                deviceKeyCacheTime = context.getFileStreamPath("device_key").lastModified()
            } else {
                deviceKeyCacheTime = -1
            }
        } catch (e: Exception) {
            deviceKeyCacheTime = -1
        }
    }

    suspend fun fetchDeviceKey(): Boolean {
        ProfileManager.ensureInitialized(context)
        deviceKeyLock.withLock {
            try {
                if (deviceKeyCacheTime == 0L) readDeviceKey()
                val currentTime = System.currentTimeMillis()
                if (deviceKeyCacheTime > 0 && currentTime - deviceKeyCacheTime in 0 until DEVICE_KEY_TIMEOUT) {
                    return deviceKey != null
                }
                if (!keyRetry.ready(SystemClock.elapsedRealtime())) return false
                val lastCheckinInfo = LastCheckinInfo.read(context)
                val registration = RegisterRequest().build(context)
                    .checkin(lastCheckinInfo)
                    .app(Constants.GMS_PACKAGE_NAME, Constants.GMS_PACKAGE_SIGNATURE_SHA1, BuildConfig.VERSION_CODE)
                    .sender(REGISTER_SENDER)
                    .extraParam("scope", REGISTER_SCOPE)
                val token = InternalRegistration.CERTIFICATION.register(context, registration) ?: return false
                val androidId = lastCheckinInfo.androidId
                val sessionId = Random.nextLong()
                val data = hashMapOf(
                        "dg_androidId" to androidId.toString(16),
                        "dg_session" to sessionId.toString(16),
                        "dg_gmsCoreVersion" to BuildConfig.VERSION_CODE.toString(),
                        "dg_sdkVersion" to Build.VERSION.SDK_INT.toString()
                )
                val droidGuardResult = try {
                    DroidGuardClient.getResults(context, "devicekey", data).await()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                val request = DeviceKeyRequest(
                        droidGuardResult = droidGuardResult,
                        androidId = lastCheckinInfo.androidId,
                        sessionId = sessionId,
                        versionInfo = DeviceKeyRequest.VersionInfo(Build.VERSION.SDK_INT, BuildConfig.VERSION_CODE),
                        token = token
                )
                Log.d(TAG, "Requesting device key")
                val deferredResponse = CompletableDeferred<ByteArray?>()
                val endpoint = "https://android.googleapis.com/auth/devicekey"
                val call = object : Request<ByteArray?>(Method.POST, endpoint, null) {
                    override fun getBody(): ByteArray = request.encode()

                    override fun getBodyContentType(): String = "application/octet-stream"

                    override fun parseNetworkResponse(response: NetworkResponse): Response<ByteArray?> {
                        return if (response.statusCode == 200) {
                            Response.success(response.data, null)
                        } else {
                            Response.success(null, null)
                        }
                    }

                    override fun deliverError(error: VolleyError) {
                        deferredResponse.completeExceptionally(error)
                    }

                    override fun deliverResponse(response: ByteArray?) {
                        deferredResponse.complete(response)
                    }

                    override fun getHeaders(): Map<String, String> {
                        return mapOf(
                                "User-Agent" to "GoogleAuth/1.4 (${Build.DEVICE} ${Build.ID}); gzip",
                                "content-type" to "application/octet-stream",
                                "app" to "com.google.android.gms",
                                "device" to androidId.toString(16)
                        )
                    }
                }
                queue.add(call)
                val bytes = try {
                    deferredResponse.await() ?: throw VolleyError()
                } catch (e: CancellationException) {
                    call.cancel()
                    throw e
                }
                val key = DeviceKey.ADAPTER.decode(bytes)
                if (key.macSecret == null) throw VolleyError()
                context.openFileOutput("device_key", Context.MODE_PRIVATE).use { it.write(bytes) }
                deviceKeyCacheTime = currentTime
                deviceKey = key
                keyRetry.succeeded()
                return true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val response = (e as? VolleyError)?.networkResponse
                val status = response?.statusCode ?: 0
                val seconds = RegisterResponse.retrySeconds(response?.headers?.get("Retry-After"),
                    System.currentTimeMillis())
                keyRetry.failed(SystemClock.elapsedRealtime(), status, seconds)
                val event = if (status in 400..499) TransportEvent.DEVICE_KEY_REJECTED
                    else TransportEvent.DEVICE_KEY_UNAVAILABLE
                ConnectionHealth.record(context, event)
                return false
            }
        }
    }

    suspend fun getSpatulaHeader(packageName: String): String? {
        if (!fetchDeviceKey()) return null
        val key = deviceKey ?: return null
        val packageCertificateHash = context.packageManager.getCertificates(packageName).firstOrNull()
            ?.digest("SHA1")?.toBase64(Base64.NO_WRAP) ?: return null
        val macSecret = key.macSecret?.toByteArray() ?: return null
        val mac = Mac.getInstance("HMACSHA256")
        mac.init(SecretKeySpec(macSecret, "HMACSHA256"))
        val hmac = mac.doFinal("$packageName$packageCertificateHash".toByteArray())
        val proto = SpatulaHeaderProto(
            packageInfo = SpatulaHeaderProto.PackageInfo(packageName, packageCertificateHash),
            hmac = of(*hmac),
            deviceId = key.deviceId,
            keyId = key.keyId,
            keyCert = key.keyCert ?: of()
        )
        Log.d(TAG, "Created spatula header")
        return Base64.encodeToString(proto.encode(), Base64.NO_WRAP)
    }

    companion object {
        private const val TAG = "AppCertManager"
        private const val DEVICE_KEY_TIMEOUT = 60 * 60 * 1000L
        private const val REGISTER_SENDER = "745476177629"
        private val keyRetry = RegistrationRetry()
        private const val REGISTER_SCOPE = "DeviceKeyRequest"
        private val deviceKeyLock = Mutex()
        private var deviceKey: DeviceKey? = null
        private var deviceKeyCacheTime = 0L
    }
}

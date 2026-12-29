/*
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */
package org.microg.gms.auth

import android.content.pm.PackageManager
import org.microg.gms.utils.digest
import org.microg.gms.utils.getCertificates
import java.security.MessageDigest

/** AccountManager supplies the account boundary. Neither service text nor URI query syntax delimits fields. */
internal class GrantIdentity(
    app: String,
    private val installedSigner: String,
    private val target: String,
    private val effectiveSigner: String,
    private val networkApp: String,
    private val service: String,
    private val clientId: String?,
    private val delegation: Int,
    private val delegatee: String?,
    private val email: String?,
    private val profile: String?,
    private val legacy: String,
    private val legacyExact: Boolean
) {
    private val family: String
    private val scopes: Set<String>?

    init {
        require(installedSigner.isNotBlank() && effectiveSigner.isNotBlank())
        require(if (delegation == 0) delegatee == null else !delegatee.isNullOrBlank())
        // Sort only ordinary OAuth scopes. Audience, service, and server-code descriptors are opaque.
        scopes = ordinaryScopes(service)
        val canonical = scopes?.joinToString(" ", prefix = "oauth2:") ?: service
        val id = digestFields(installedSigner, target, effectiveSigner, networkApp,
            if (scopes == null) "service" else "scopes", canonical, clientId,
            delegation.toString(), delegatee, email, profile)
        family = "$app:v2:$id"
    }

    val permissionKey = "grant.$family"
    val legacyPermission = "perm.$legacy"

    fun shape(): GrantShape {
        RecentRequests.find(permissionKey)?.let { return it }
        val info = RequestInfo.classify(service, scopes?.size, delegation != 0)
        val audience = when (info.family) {
            RequestFamily.ID_TOKEN -> service.substringAfter("audience:server:client_id:")
            RequestFamily.SERVER_CODE -> service.substringAfter("oauth2:server:client_id:", "")
                .substringBefore(":api_scope:")
            else -> null
        }
        return RecentRequests.remember(GrantShape(
            permissionKey, info, digestFields(installedSigner, target, effectiveSigner, networkApp),
            digestFields(clientId, audience), digestFields(delegation.toString(), delegatee),
            digestFields(email, profile)
        ))
    }

    // Only broker-generated consent sessions and ID nonces are ephemeral. Their tokens are never interchangeable.
    fun tokenKey(transientOptions: String?): String =
        if (transientOptions == null) family else "$family:${digestFields(transientOptions)}"

    // Old grants never establish a new grant family. Only the same unambiguous request may use its old record.
    fun legacyKey(transientOptions: String?): String? = legacy.takeIf { legacyExact && transientOptions == null }

    fun includesToken(key: String): Boolean = key == family || key.startsWith("$family:")

    fun includesLegacy(key: String): Boolean = legacyVariant(legacy, key)

    fun canRevokeRemotely(key: String): Boolean = includesToken(key) || (legacyExact && includesLegacy(key))

    // A partial response is useful to its caller, but must not authorize another silent request for the full set.
    fun coversRequestedScopes(granted: String?): Boolean {
        if (scopes.isNullOrEmpty()) return true
        val evidence = GrantedScopes.normalize(granted) ?: return false
        return evidence.split(' ').containsAll(scopes)
    }

    companion object {
        fun ordinaryScopes(service: String): Set<String>? =
            if (service.startsWith("oauth2:") && !service.startsWith("oauth2:server:")) {
                service.substring(7).split(' ').filter { it.isNotEmpty() }.toSortedSet()
            } else null

        fun digestFields(vararg fields: String?): String {
            val digest = MessageDigest.getInstance("SHA-256")
            for (field in fields) {
                // Include nulls and lengths, even when a field contains a separator or a URL.
                val bytes = field?.toByteArray()
                val size = bytes?.size ?: -1
                for (shift in 24 downTo 0 step 8) digest.update((size ushr shift).toByte())
                if (bytes != null) digest.update(bytes)
            }
            return digest.digest().hex()
        }

        private fun ByteArray.hex(): String = buildString(size * 2) {
            val digits = "0123456789abcdef"
            for (b in this@hex) {
                append(digits[(b.toInt() and 255) ushr 4])
                append(digits[b.toInt() and 15])
            }
        }

        @JvmStatic
        fun forApp(
            pm: PackageManager, app: String, installedSigner: String?, target: String, effective: String,
            networkApp: String, service: String,
            client: String?, delegation: Int, delegatee: String?, email: String?, profile: String?, legacy: String
        ): GrantIdentity {
            val signer = installedSigner ?: try {
                ConsentRequest.signer(pm, app)
            } catch (_: PackageManager.NameNotFoundException) {
                throw SecurityException("Missing application signer")
            }
            // v1 didn't bind the installed signer behind a translated identity or the OAuth server client.
            val exact = app == target && app == networkApp && client == null && delegation == 0 &&
                email == null && profile == null && '?' !in service &&
                pm.getCertificates(app).singleOrNull()?.digest("SHA-1")?.hex()?.equals(effective, true) == true
            return GrantIdentity(app, signer, target, effective, networkApp, service, client,
                delegation, delegatee, email, profile, legacy, exact)
        }

        // v1 generated these fields in a fixed order. Remove exactly one encoded options field for cleanup only.
        private fun legacyVariant(plain: String, key: String): Boolean {
            if (key == plain) return true
            val query = key.indexOf('?')
            if (query < 0 || !key.regionMatches(0, plain, 0, query)) return false
            val fields = key.substring(query + 1).split('&')
            val options = fields.singleOrNull { it.startsWith("token_request_options=") } ?: return false
            val rest = fields.filterNot { it == options }
            return key.substring(0, query) + (if (rest.isEmpty()) "" else "?" + rest.joinToString("&")) == plain
        }
    }
}

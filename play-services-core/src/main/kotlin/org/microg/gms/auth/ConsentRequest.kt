/*
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.auth

import android.accounts.Account
import android.accounts.AccountManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build.VERSION.SDK_INT
import android.os.Bundle
import com.google.android.gms.common.internal.CertData
import org.microg.gms.auth.AuthManagerServiceImpl.KEY_DELEGATEE_USER_ID
import org.microg.gms.auth.AuthManagerServiceImpl.KEY_DELEGATION_TYPE
import org.microg.gms.auth.loginservice.AccountAuthenticator.KEY_OVERRIDE_CERTIFICATE
import org.microg.gms.auth.loginservice.AccountAuthenticator.KEY_OVERRIDE_PACKAGE
import org.microg.gms.common.PackageUtils
import org.microg.gms.utils.digest
import org.microg.gms.utils.getCertificates
import org.microg.gms.utils.toHexString
import java.security.MessageDigest

internal class ConsentBinding(
    val uid: Int,
    val requester: String,
    val signer: String,
    val route: AuthRoute,
    val delegationType: Int,
    val delegatee: String?,
    val overridePackage: String?,
    val overrideBytes: ByteArray?,
    val clientId: String? = null,
    val email: String? = null,
    val profile: String? = null
) {
    init {
        require(uid > 0 && requester.isNotBlank() && signer.isNotBlank())
        require(route != AuthRoute.OTHER)
        if (route == AuthRoute.SIGN_IN || route == AuthRoute.IDENTITY) {
            require(clientId == null || clientId.isNotBlank())
            require(email == null || email == "0" || email == "1")
            require(profile == null || profile == "0" || profile == "1")
        } else require(clientId == null && email == null && profile == null)
        require(if (delegationType == 0) delegatee == null else {
            route == AuthRoute.DIRECT && delegationType > 0 && !delegatee.isNullOrBlank() &&
                delegatee.none { it.isWhitespace() || it.isISOControl() }
        })
        require(if (overridePackage == null) overrideBytes == null else {
            route == AuthRoute.ACCOUNT_MANAGER && packagePattern.matches(overridePackage) &&
                overrideBytes != null && overrideBytes.size >= 25 // CertData's minimum length
        })
    }

    val target get() = overridePackage ?: requester
    val legacy get() = route != AuthRoute.DIRECT

    // A retry can arrive from a new process. Retain the original request for all verification and delivery.
    fun reviewKey(name: String, type: String, service: String): ReviewKey {
        val scopes = GrantIdentity.ordinaryScopes(service)
        val request = GrantIdentity.digestFields(
            requester, uid.toString(), signer, route.name, overridePackage, overrideBytes?.toHexString(),
            delegationType.toString(), delegatee, clientId, email, profile,
            if (scopes == null) "service" else "scopes", scopes?.joinToString(" ") ?: service
        )
        return ReviewKey(GrantIdentity.digestFields(name, type), request)
    }

    fun permissionItems(service: String): Array<String> {
        val scopes = when {
            service.startsWith("audience:server:client_id:") -> "openid"
            service.startsWith("oauth2:server:client_id:") -> service.substringAfter(":api_scope:", "")
            service.startsWith("oauth2:") || service.startsWith("oauth:") -> service.substringAfter(':')
            else -> return arrayOf(service)
        }
        val items = scopes.split(' ').filterTo(linkedSetOf()) { it.isNotBlank() }
        if (email == "1") items.add("email")
        if (profile == "1") items.add("profile")
        if (items.isEmpty()) items.add("")
        return items.toTypedArray()
    }

    fun matches(pkg: String?, installedUid: Int, installedSigner: String) =
        requester == pkg && uid == installedUid && signer == installedSigner

    companion object {
        private val packagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)*")

        fun direct(uid: Int, pkg: String, signer: String, type: Int, hasTarget: Boolean,
                   target: String?): ConsentBinding {
            // Some clients send zero explicitly. Supplying a null or mistyped target is not the same as omitting it.
            require(hasTarget == (type != 0))
            return ConsentBinding(uid, pkg, signer, AuthRoute.DIRECT, type, target, null, null)
        }
    }
}

/** The entire request is one pinned extra, including absent delegation and override fields on pre-M. */
internal class ConsentRequest private constructor(
    val account: Account,
    val service: String,
    val binding: ConsentBinding,
    private val pid: Int
) {
    init {
        require(account.name.isNotBlank() && service.isNotBlank())
        require(account.type == AuthConstants.DEFAULT_ACCOUNT_TYPE || account.type == AuthConstants.WORK_ACCOUNT_TYPE)
    }

    val legacy get() = binding.legacy
    fun permissionItems() = binding.permissionItems(service)
    val requester get() = binding.requester
    val reviewKey get() = binding.reviewKey(account.name, account.type, service)
    val overrideCertificate get() = binding.overrideBytes?.let { CertData(it) }

    fun verify(context: Context) {
        val checked = PackageUtils.getAndCheckPackage(context, requester, binding.uid, pid)
        val pm = context.packageManager
        try {
            val uid = pm.getApplicationInfo(requester, 0).uid
            if (!binding.matches(checked, uid, signer(pm, requester))) throw SecurityException()
        } catch (_: PackageManager.NameNotFoundException) {
            throw SecurityException()
        }
    }

    fun overrideKey(context: Context): String {
        val certificate = context.packageManager.getCertificates(requester).firstOrNull() ?: throw SecurityException()
        val from = certificate.digest("SHA-256").toHexString()
        val to = requireNotNull(overrideCertificate).digest("SHA-256").toHexString()
        return "override.$requester:$from:${binding.target}:$to"
    }

    private fun overrideAllowed(context: Context): Boolean {
        if (binding.overridePackage == null || requester == context.packageName) return true
        val key = overrideKey(context)
        val manager = AccountManager.get(context)
        if (manager.getUserData(account, key) != "1") return false
        LocalAccess.track(context, account, requester, key)
        return manager.getUserData(account, key) == "1"
    }

    fun manager(context: Context): AuthManager = managerIfAuthorized(context) ?: throw SecurityException()

    fun managerIfAuthorized(context: Context): AuthManager? {
        verify(context)
        if (!overrideAllowed(context)) return null
        return AuthManager(context, account.name, binding.target, service).apply {
            route = binding.route
            setInstalledSigner(binding.signer)
            setAccountType(this@ConsentRequest.account.type)
            val signature = overrideCertificate?.digest("SHA1")?.toHexString()
                ?: PackageUtils.firstSignatureDigest(context, requester)
            if (signature.isNullOrBlank()) throw SecurityException()
            setPackageSignature(signature)
            if (binding.overridePackage != null) setOverrideRequester(requester)
            setDelegation(binding.delegationType, binding.delegatee)
            if (this@ConsentRequest.service.startsWith("oauth2:") &&
                !this@ConsentRequest.service.startsWith("oauth2:server:client_id:")) {
                includeGrantedScopes = "1"
            }
            if (binding.route == AuthRoute.SIGN_IN || binding.route == AuthRoute.IDENTITY) {
                binding.clientId?.let { setOAuthClient(it) }
                includeEmail = binding.email
                includeProfile = binding.profile
            }
        }
    }

    fun attach(intent: Intent) {
        intent.putExtra(REQUEST, Bundle().apply {
            putString(AccountManager.KEY_ACCOUNT_NAME, account.name)
            putString(AccountManager.KEY_ACCOUNT_TYPE, account.type)
            putString(AccountManager.KEY_AUTHTOKEN, service)
            putString(AccountManager.KEY_ANDROID_PACKAGE_NAME, requester)
            putInt(AccountManager.KEY_CALLER_UID, binding.uid)
            putInt(AccountManager.KEY_CALLER_PID, pid)
            putString(SIGNER, binding.signer)
            putString(ROUTE, binding.route.name)
            putString(CLIENT_ID, binding.clientId)
            putString(EMAIL, binding.email)
            putString(PROFILE, binding.profile)
            putInt(KEY_DELEGATION_TYPE, binding.delegationType)
            putString(KEY_DELEGATEE_USER_ID, binding.delegatee)
            putString(KEY_OVERRIDE_PACKAGE, binding.overridePackage)
            putByteArray(KEY_OVERRIDE_CERTIFICATE, binding.overrideBytes)
        })
    }

    companion object {
        private const val REQUEST = "consent_request"
        private const val SIGNER = "requester_signer"
        private const val ROUTE = "route"
        private const val CLIENT_ID = "client_id"
        private const val EMAIL = "include_email"
        private const val PROFILE = "include_profile"

        fun signIn(context: Context, pkg: String, account: Account, service: String, clientId: String?,
                   email: String?, profile: String?, route: AuthRoute): ConsentRequest {
            require(route == AuthRoute.SIGN_IN || route == AuthRoute.IDENTITY)
            val pm = context.packageManager
            val uid = pm.getApplicationInfo(pkg, 0).uid
            val binding = ConsentBinding(uid, pkg, signer(pm, pkg), route, 0, null, null, null,
                clientId, email, profile)
            return ConsentRequest(account, service, binding, 0)
        }

        @JvmStatic
        @Suppress("DEPRECATION")
        @Throws(PackageManager.NameNotFoundException::class)
        fun signer(pm: PackageManager, pkg: String): String {
            val installed = if (SDK_INT >= 28) {
                pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners
            } else {
                pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES).signatures
            }
            if (installed.isNullOrEmpty()) throw SecurityException()
            val digest = MessageDigest.getInstance("SHA-256")
            return installed.map { digest.digest(it.toByteArray()).toHexString() }.sorted().joinToString(":")
        }

        @JvmStatic
        fun capture(context: Context, account: Account, service: String, pkg: String, uid: Int, pid: Int,
                    route: AuthRoute, options: Bundle): ConsentRequest {
            val pm = context.packageManager
            val signer = try {
                signer(pm, pkg)
            } catch (_: PackageManager.NameNotFoundException) {
                throw SecurityException()
            }
            if (route == AuthRoute.DIRECT) {
                val type = if (options.containsKey(KEY_DELEGATION_TYPE)) options.getInt(KEY_DELEGATION_TYPE, -1) else 0
                val binding = ConsentBinding.direct(uid, pkg, signer, type, options.containsKey(KEY_DELEGATEE_USER_ID),
                    options.getString(KEY_DELEGATEE_USER_ID))
                return ConsentRequest(account, service, binding, pid)
            }
            require(route == AuthRoute.ACCOUNT_MANAGER)
            var target: String? = null
            var certificate: ByteArray? = null
            if (options.containsKey(KEY_OVERRIDE_PACKAGE) || options.containsKey(KEY_OVERRIDE_CERTIFICATE)) {
                target = if (options.containsKey(KEY_OVERRIDE_PACKAGE)) {
                    requireNotNull(options.getString(KEY_OVERRIDE_PACKAGE))
                } else pkg
                certificate = if (options.containsKey(KEY_OVERRIDE_CERTIFICATE)) {
                    requireNotNull(options.getByteArray(KEY_OVERRIDE_CERTIFICATE))
                } else pm.getCertificates(pkg).firstOrNull()?.bytes ?: throw SecurityException()
            }
            val binding = ConsentBinding(uid, pkg, signer, route, 0, null, target, certificate)
            return ConsentRequest(account, service, binding, pid)
        }

        @JvmStatic
        fun read(intent: Intent): ConsentRequest = with(requireNotNull(intent.getBundleExtra(REQUEST))) {
            val account = Account(requireNotNull(getString(AccountManager.KEY_ACCOUNT_NAME)),
                requireNotNull(getString(AccountManager.KEY_ACCOUNT_TYPE)))
            val route = AuthRoute.valueOf(requireNotNull(getString(ROUTE)))
            val binding = ConsentBinding(getInt(AccountManager.KEY_CALLER_UID),
                requireNotNull(getString(AccountManager.KEY_ANDROID_PACKAGE_NAME)), requireNotNull(getString(SIGNER)),
                route, getInt(KEY_DELEGATION_TYPE, -1), getString(KEY_DELEGATEE_USER_ID),
                getString(KEY_OVERRIDE_PACKAGE), getByteArray(KEY_OVERRIDE_CERTIFICATE),
                getString(CLIENT_ID), getString(EMAIL), getString(PROFILE))
            ConsentRequest(account, requireNotNull(getString(AccountManager.KEY_AUTHTOKEN)), binding,
                getInt(AccountManager.KEY_CALLER_PID))
        }
    }
}

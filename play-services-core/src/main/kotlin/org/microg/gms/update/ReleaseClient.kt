/*
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */

@file:Suppress("DEPRECATION")

package org.microg.gms.update

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build.VERSION.SDK_INT
import android.os.SystemClock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipFile
import javax.net.ssl.HttpsURLConnection

private const val RELEASES = "https://api.github.com/repos/$REPOSITORY/releases?per_page=20"
private const val INDEX_LIMIT = 2L * 1024 * 1024
private const val SUMS_LIMIT = 64L * 1024
private val signatureFlags =
    if (SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES

private fun ByteArray.hex() = joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }

private fun PackageInfo.identity(): Identity {
    val signers = if (SDK_INT >= 28) signingInfo?.apkContentsSigners else signatures
    val signer = signers?.singleOrNull()?.let { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).hex() }
    val code = if (SDK_INT >= 28) longVersionCode else versionCode.toLong()
    val debug = requireNotNull(applicationInfo).flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    return Identity(packageName, versionName.orEmpty(), code, signer, debug)
}

internal fun Context.installedIdentity(): Identity = packageManager.getPackageInfo(packageName, signatureFlags).identity()

private fun nativeAbis(file: File): Set<String> = ZipFile(file).use { zip ->
    val abis = mutableSetOf<String>()
    val entries = zip.entries()
    while (entries.hasMoreElements()) {
        val name = entries.nextElement().name
        if (name.startsWith("lib/") && name.endsWith(".so")) abis.add(name.substringAfter('/').substringBefore('/'))
    }
    abis
}

private suspend fun fetch(
    address: String,
    output: OutputStream,
    limit: Long,
    asset: Asset? = null,
    redirect: Boolean = true
): String? {
    val connection = URL(address).openConnection() as HttpsURLConnection
    val deadline = SystemClock.elapsedRealtime() + if (limit == MAX_APK_BYTES) 300_000 else 60_000
    try {
        connection.apply {
            instanceFollowRedirects = false
            connectTimeout = 15_000
            readTimeout = 30_000
            useCaches = false
            setRequestProperty("Accept-Encoding", "identity")
            setRequestProperty("User-Agent", "RVX-GmsCore-Updater")
        }
        when (connection.responseCode) {
            200 -> Unit
            301, 302, 303, 307, 308 -> {
                val location = connection.getHeaderField("Location")
                require(redirect && asset != null && location != null && acceptedRedirect(location))
                connection.disconnect()
                return fetch(location, output, limit, asset, false)
            }
            else -> throw IOException()
        }
        val expected = asset?.size ?: limit
        require(expected in 1..limit && connection.contentLength <= expected)
        val digest = if (asset != null) MessageDigest.getInstance("SHA-256") else null
        var total = 0L
        connection.inputStream.use { input ->
            val buffer = ByteArray(32 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                if (SystemClock.elapsedRealtime() > deadline) throw IOException()
                val read = input.read(buffer)
                if (read == -1) break
                total += read
                require(total <= expected)
                digest?.update(buffer, 0, read)
                output.write(buffer, 0, read)
            }
        }
        require(asset == null || total == expected)
        return digest?.digest()?.hex()
    } finally {
        connection.disconnect()
    }
}

private suspend fun text(url: String, limit: Long, asset: Asset? = null): String {
    val bytes = ByteArrayOutputStream()
    val digest = fetch(url, bytes, limit, asset)
    require(asset == null || digest != null && asset.matches(digest))
    return bytes.toString("UTF-8")
}

private fun JSONObject.asset(tag: String): Asset {
    val digest = if (isNull("digest")) null else getString("digest").also {
        require(it.startsWith("sha256:"))
    }.removePrefix("sha256:")
    val asset = Asset(getString("name"), getLong("size"), digest)
    require(getString("browser_download_url") == asset.url(tag))
    return asset
}

internal suspend fun Context.latestRelease(preview: Boolean): Release? {
    val installed = requireNotNull(Version.forLookup(installedIdentity().name))
    val profile = requireNotNull(Profile.installed(nativeAbis(File(applicationInfo.sourceDir))))
    val releases = JSONArray(text(RELEASES, INDEX_LIMIT))
    var best: Release? = null
    for (index in 0 until releases.length()) {
        val json = releases.getJSONObject(index)
        val prerelease = json.getBoolean("prerelease")
        val tag = json.getString("tag_name")
        val version = newerVersion(
            tag, best?.version ?: installed, json.getBoolean("draft"), prerelease, preview
        ) ?: continue
        val assets = json.getJSONArray("assets")
        val files = buildList {
            for (i in 0 until assets.length()) {
                val item = assets.getJSONObject(i)
                val name = item.getString("name")
                if (name == "SHA256SUMS" || name.startsWith("rvx-gmscore-${version.name}-${version.edition}-")) {
                    add(item.asset(tag))
                }
            }
        }
        val (target, apk) = chooseAsset(version, profile, files) ?: continue
        val sums = files.firstOrNull { it.name == "SHA256SUMS" }
        val notes = if (json.isNull("body")) "" else json.getString("body")
        best = Release(tag, version, target, apk, sums, notes, prerelease)
    }
    return best
}

internal suspend fun Context.downloadVerified(release: Release): File {
    val installed = installedIdentity()
    require(installed.official)
    val expected = release.checksums?.let { sums ->
        publishedChecksum(text(sums.url(release.tag), SUMS_LIMIT, sums), release.apk.name)
    }
    val directory = File(cacheDir, "rvx-updates")
    if (!directory.isDirectory && !directory.mkdirs()) throw IOException()
    // Keep unverified archives outside the FileProvider root, including on older package parsers requiring .apk.
    val part = File.createTempFile("rvx-download-", ".apk", cacheDir)
    try {
        val actual = part.outputStream().use { fetch(release.apk.url(release.tag), it, MAX_APK_BYTES, release.apk) }
        require(actual != null && release.apk.matches(actual, expected))
        val candidate = requireNotNull(packageManager.getPackageArchiveInfo(part.absolutePath, signatureFlags))
        require(installed.accepts(candidate.identity(), release.version, release.profile, nativeAbis(part)))
        currentCoroutineContext().ensureActive()
        val verified = File(directory, "$actual.apk")
        if (!part.renameTo(verified)) throw IOException()
        directory.listFiles()?.forEach { if (it != verified) it.delete() }
        return verified
    } finally {
        part.delete()
    }
}

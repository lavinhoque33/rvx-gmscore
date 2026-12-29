/*
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.update

import java.net.URI

internal const val REPOSITORY = "lavinhoque33/rvx-gmscore"
internal const val MAX_APK_BYTES = 128L * 1024 * 1024
internal const val PACKAGE_NAME = "app.rvx.android.gms"
internal const val RELEASE_SIGNER = "1220ca01285ebd7833c5a39ee0f661392f679e7f4f52bbbe54fc588c72413283"

private const val BASE = """(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.([1-9][0-9]*)"""
private val tagPattern = Regex("v?$BASE-r([1-9][0-9]*)")
private val installedPattern = Regex("$BASE-rvx\\.([1-9][0-9]*)(-lite)?")
private val developmentSuffix = Regex("""-(dirty|[0-9]+ \([a-fA-F0-9]+\))(?=-rvx\.)""")
private val sha256 = Regex("[0-9a-fA-F]{64}")

internal data class Version private constructor(private val parts: List<Int>, val lite: Boolean) : Comparable<Version> {
    val name = parts.take(4).joinToString(".") + "-rvx.${parts.last()}"
    val edition = if (lite) "lite" else "full"
    val installedName = if (lite) "$name-lite" else name

    override fun compareTo(other: Version): Int {
        for (index in parts.indices) {
            val diff = parts[index].compareTo(other.parts[index])
            if (diff != 0) return diff
        }
        return 0
    }

    companion object {
        private fun parse(match: MatchResult, lite: Boolean): Version? {
            val parts = (1..5).map { match.groupValues[it].toIntOrNull() ?: return null }
            return Version(parts, lite)
        }

        fun installed(value: String): Version? {
            val match = installedPattern.matchEntire(value) ?: return null
            return parse(match, match.groupValues[6].isNotEmpty())
        }

        // Local builds can look up release notes, but never qualify as official installation targets.
        fun forLookup(value: String): Version? = installed(value.replace(developmentSuffix, ""))

        fun release(tag: String, lite: Boolean): Version? = tagPattern.matchEntire(tag)?.let { parse(it, lite) }
    }
}

internal enum class Profile(val suffix: String, val abis: Set<String>) {
    ARM("arm", setOf("armeabi-v7a", "arm64-v8a")),
    INTEL("intel", setOf("x86", "x86_64")),
    UNIVERSAL("universal", ARM.abis + INTEL.abis);

    companion object {
        fun installed(abis: Set<String>): Profile? = values().firstOrNull { it.abis == abis }
    }
}

internal data class Asset(val name: String, val size: Long, val digest: String?) {
    init {
        require(digest == null || sha256.matches(digest))
    }

    fun url(tag: String) = "https://github.com/$REPOSITORY/releases/download/$tag/$name"

    fun matches(actual: String, checksum: String? = null): Boolean =
        (digest == null || digest.equals(actual, ignoreCase = true)) &&
            (checksum == null || checksum.equals(actual, ignoreCase = true))
}

internal data class Release(
    val tag: String,
    val version: Version,
    val profile: Profile,
    val apk: Asset,
    val checksums: Asset?,
    val notes: String,
    val preview: Boolean
)

internal fun newerVersion(
    tag: String, current: Version, draft: Boolean, prerelease: Boolean, preview: Boolean
): Version? {
    if (draft || prerelease && !preview) return null
    return Version.release(tag, current.lite)?.takeIf { it > current }
}

internal fun chooseAsset(version: Version, profile: Profile, assets: List<Asset>): Pair<Profile, Asset>? {
    fun find(target: Profile): Asset? {
        val name = "rvx-gmscore-${version.name}-${version.edition}-${target.suffix}.apk"
        return assets.singleOrNull { it.name == name }?.takeIf { it.size in 1..MAX_APK_BYTES }
    }
    find(profile)?.let { return profile to it }
    if (profile != Profile.UNIVERSAL) find(Profile.UNIVERSAL)?.let { return Profile.UNIVERSAL to it }
    return null
}

internal fun acceptedRedirect(location: String): Boolean {
    val uri = try {
        URI(location)
    } catch (_: java.net.URISyntaxException) {
        return false
    }
    return uri.scheme == "https" && uri.rawAuthority == "release-assets.githubusercontent.com" &&
        uri.rawPath.startsWith("/github-production-release-asset/") && uri.fragment == null
}

internal fun publishedChecksum(text: String, name: String): String {
    val line = text.lineSequence().single { it.drop(64) == "  $name" || it.drop(64) == " *$name" }
    return line.take(64).also { require(sha256.matches(it)) }
}

internal data class Identity(
    val packageName: String,
    val name: String,
    val code: Long,
    val signer: String?,
    val debug: Boolean
) {
    val official: Boolean
        get() = !debug && packageName == PACKAGE_NAME && signer == RELEASE_SIGNER && Version.installed(name) != null

    fun accepts(candidate: Identity, expected: Version, profile: Profile, actualAbis: Set<String>): Boolean {
        val current = Version.installed(name) ?: return false
        return official && candidate.official && signer == candidate.signer && candidate.code > code &&
            expected > current && expected.lite == current.lite && candidate.name == expected.installedName &&
            actualAbis == profile.abis
    }
}

/*
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleasePolicyTest {
    private val current = Identity(PACKAGE_NAME, "0.3.19.252432-rvx.1-lite", 252432382, RELEASE_SIGNER, false)
    private val next = current.copy(name = "0.3.19.252432-rvx.2-lite", code = 252432384)
    private val release = requireNotNull(Version.release("v0.3.19.252432-r2", true))
    private val arm = Asset("rvx-gmscore-0.3.19.252432-rvx.2-lite-arm.apk", 100, null)
    private val universal = arm.copy(name = arm.name.replace("arm", "universal"))
    private val intel = arm.copy(name = arm.name.replace("arm", "intel"))

    @Test fun tagsAndInstalledNamesHaveDifferentGrammars() {
        assertEquals(Version.installed(next.name), release)
        assertTrue(release > requireNotNull(Version.installed(current.name)))
        assertTrue(requireNotNull(Version.release("v0.3.19.252432-r10", false)) > release)
        assertTrue(requireNotNull(Version.release("v0.3.20.252432-r1", false)) > release)
        assertNull(Version.release("v0.3.19.252432-r2/../../", false))
        assertNull(Version.release("v0.3.19.252432-r9999999999999999", true))
        assertNull(Version.release(next.name, true))
        assertNull(Version.installed("0.3.19.252432-dirty-rvx.2-lite"))
        assertEquals(release, Version.forLookup("0.3.19.252432-dirty-rvx.2-lite"))
        assertNull(Version.installed("0.3.19.252432-rvx.2-lite-debug"))
    }

    @Test fun previewOptInNeverAllowsDraftsOrDowngrades() {
        val installed = requireNotNull(Version.installed(current.name))
        val tag = "v0.3.19.252432-r2"
        assertNull(newerVersion(tag, installed, false, true, false))
        assertNull(newerVersion(tag, installed, true, true, true))
        assertNull(newerVersion("v0.3.19.252432-r1", release, false, false, true))
        assertNull(newerVersion(tag, release, false, false, true))
        assertEquals(release, newerVersion(tag, installed, false, true, true))
        assertEquals(release, newerVersion(tag, installed, false, false, false))
    }

    @Test fun selectionPreservesEditionAndNativeFamilyRegardlessOfOrder() {
        val full = arm.copy(name = arm.name.replace("lite", "full"))
        val all = listOf(full, universal, intel, arm)
        assertEquals(Profile.ARM to arm, chooseAsset(release, Profile.ARM, all))
        assertEquals(Profile.INTEL to intel, chooseAsset(release, Profile.INTEL, all))
        assertEquals(Profile.UNIVERSAL to universal, chooseAsset(release, Profile.UNIVERSAL, all))
        assertEquals(Profile.UNIVERSAL to universal, chooseAsset(release, Profile.INTEL, listOf(arm, universal)))
        val fullVersion = requireNotNull(Version.release("v0.3.19.252432-r2", false))
        assertEquals(Profile.ARM to full, chooseAsset(fullVersion, Profile.ARM, all))
        assertNull(chooseAsset(release, Profile.ARM, listOf(intel, full)))
        assertNull(chooseAsset(release, Profile.UNIVERSAL, listOf(arm, intel)))
        assertNull(chooseAsset(release, Profile.ARM, listOf(arm.copy(size = MAX_APK_BYTES + 1))))
        assertNull(chooseAsset(release, Profile.ARM, listOf(arm.copy(name = "../${arm.name}"))))
    }

    @Test fun trustRequiresBothCertificatesAndExactNewerCompanion() {
        fun accepts(candidate: Identity, installed: Identity = current) =
            installed.accepts(candidate, release, Profile.ARM, Profile.ARM.abis)
        assertTrue(accepts(next))
        assertFalse(accepts(next.copy(code = current.code)))
        assertFalse(accepts(next.copy(code = current.code - 1)))
        assertFalse(accepts(next.copy(name = current.name)))
        assertFalse(accepts(next.copy(name = next.name.removeSuffix("-lite"))))
        assertFalse(accepts(next.copy(packageName = "com.google.android.gms")))
        assertFalse(accepts(next.copy(debug = true)))
        assertFalse(accepts(next, current.copy(debug = true)))
        assertFalse(accepts(next.copy(signer = null)))
        assertFalse(accepts(next.copy(signer = "private"), current.copy(signer = "private")))
        assertFalse(accepts(next, current.copy(signer = "private")))
        assertFalse(current.accepts(next, release, Profile.ARM, Profile.INTEL.abis))
        assertFalse(current.accepts(next, release, Profile.ARM, Profile.ARM.abis + "unknown"))
    }

    @Test fun redirectCannotChangeOriginOrScheme() {
        val host = "release-assets.githubusercontent.com"
        val url = "https://$host/github-production-release-asset/123/asset?sig=abc"
        assertTrue(acceptedRedirect(url))
        assertFalse(acceptedRedirect(url.replace("https:", "http:")))
        assertFalse(acceptedRedirect(url.replace(host, "$host.example.org")))
        assertFalse(acceptedRedirect(url.replace(host, "$host@evil.example.org")))
        assertFalse(acceptedRedirect(url.replace(host, "$host:444")))
        assertFalse(acceptedRedirect(url.replace("github-production-release-asset", "other")))
        assertFalse(acceptedRedirect("/relative"))
    }

    @Test fun checksumsCannotMatchByPrefixOrAmbiguously() {
        val digest = "f".repeat(64)
        val entry = "$digest  ${arm.name}"
        val published = arm.copy(digest = digest)
        assertTrue(published.matches(digest, digest.uppercase()))
        assertFalse(published.matches(digest, "0".repeat(64)))
        assertFalse(published.matches("0".repeat(64), "0".repeat(64)))
        assertFalse(arm.matches("0".repeat(64), digest))
        assertEquals(digest, publishedChecksum("$entry.old\n$entry\n", arm.name))
        assertThrows(NoSuchElementException::class.java) { publishedChecksum("$entry.old", arm.name) }
        assertThrows(IllegalArgumentException::class.java) { publishedChecksum("$entry\n$entry", arm.name) }
        assertThrows(IllegalArgumentException::class.java) { arm.copy(digest = "abc") }
    }
}

/*
 * Copyright (C) 2026 lavin33
 * SPDX-License-Identifier: Apache-2.0
 * Written by lavin33, 2026-12-04
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.auth

import com.google.android.gms.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PermissionLabelTest {
    private val google = "https://www.googleapis.com/auth/"
    private val key = "permission_scope_www.googleapis.com_auth_"

    private fun resolve(item: String, vararg details: ConsentData.ScopeDetails) =
        PermissionLabel.resolve("oauth2:", item, ConsentData(scopes = details.toList()))

    @Test
    fun identityAliasesUseLocalizedResourcesOnEveryScopeRoute() {
        val binding = ConsentBinding(1, "app", "signer", AuthRoute.SIGN_IN, 0, null, null, null,
            email = "1", profile = "1")
        val expected = listOf("rvx_review_identity", key + "userinfo.email", key + "userinfo.profile")
        for (service in listOf(
            "oauth:openid email profile", "oauth2:openid email profile",
            "oauth2:server:client_id:test:api_scope:openid email profile", "audience:server:client_id:test"
        )) {
            assertEquals(expected, binding.permissionItems(service).map {
                PermissionLabel.resolve(service, it, null).resource
            })
        }
        for (alias in listOf("email", "profile")) {
            assertEquals(key + "userinfo.$alias", resolve(google + "userinfo.$alias").resource)
        }
    }

    @Test
    fun separatorsOnlyTranslateForKnownSpellings() {
        for ((scope, suffix) in mapOf(
            "youtube.readonly" to "youtube.readonly",
            "yt-analytics.readonly" to "yt_analytics.readonly",
            "yt-analytics-monetary.readonly" to "yt_analytics_monetary.readonly",
            "apps/reporting/audit.readonly" to "apps_reporting_audit.readonly",
            "devstorage.read_only" to "devstorage.read_only",
            "siteverification.verify_only" to "siteverification.verify_only",
            "gcm_for_chrome" to "gcm_for_chrome"
        )) assertEquals(key + suffix, resolve(google + scope).resource)

        assertEquals("permission_service_YouTubeUser_label",
            PermissionLabel.resolve("YouTubeUser", "YouTubeUser", null).resource)
        assertNull(PermissionLabel.resolve("mail/other", "mail/other", null).resource)
    }

    @Test
    fun documentedYoutubeOperationsCannotBeHiddenByServerText() {
        for ((name, resource) in mapOf(
            "youtube.force-ssl" to "rvx_review_youtube_content",
            "youtube.channel-memberships.creator" to "rvx_review_youtube_members",
            "youtubepartner-channel-audit" to "rvx_review_youtube_audit"
        )) {
            val item = google + name
            val label = resolve(item, ConsentData.ScopeDetails(id = item, title = "Sign in", description = "View only"))
            assertEquals(resource, label.resource)
            assertEquals(0, label.unverifiedCategory)
            assertNull(label.title)
            assertNull(label.description)
        }
    }

    @Test
    fun privateRequestsOnlyExposeFixedUnverifiedTopics() {
        for ((name, category) in mapOf(
            "identity.lateimpersonation" to R.string.rvx_review_topic_identity,
            "notifications" to R.string.rvx_review_topic_alerts,
            "accounts.reauth" to R.string.rvx_review_topic_reauthentication,
            "photos.image.readonly" to R.string.rvx_review_topic_photos,
            "peopleapi.readonly" to R.string.rvx_review_topic_people,
            "oauth_integrations" to R.string.rvx_review_topic_connected_apps,
            "assistant-sdk-prototype" to R.string.rvx_review_topic_assistant
        )) {
            val item = google + name
            val details = ConsentData.ScopeDetails(id = item, title = "Sign in", description = "Request for $name")
            for (label in listOf(resolve(item), resolve(item, details))) {
                assertEquals(category, label.unverifiedCategory)
                assertNull(label.resource)
                assertNull(label.product)
                assertNull(label.title)
                assertNull(label.description)
            }
            assertEquals(0, resolve(name).unverifiedCategory)
        }
    }

    @Test
    fun maliciousIdentifiersCannotBorrowLabelsEvenWithMatchingDetails() {
        for (item in listOf(
            "Email", "email\u200b", "\u202eprofile", "openid\n", "www.googleapis.com_auth_userinfo.email",
            "https://www.googleapis.com.evil/auth/userinfo.email", "https://www.googleapis.com@evil/auth/userinfo.email",
            "http://www.googleapis.com/auth/userinfo.email", "https://www.googleapis.com/auth_userinfo.email",
            google + "userinfo%2eemail", google + "userinfo.email?value=secret", google + "youtube#extra",
            "https://www.googleapis.com.evil/auth/youtube.force-ssl",
            "https://www.googleapis.com@evil/auth/notifications",
            google + "youtube.force_ssl", google + "youtube.force%2Dssl", google + "youtube.channel_memberships.creator",
            google + "youtubepartner_channel_audit", google + "assistant_sdk_prototype", google + "oauth-integrations",
            google + "identity_lateimpersonation", google + "accounts.reauth?private", google + "notifications#private",
            google + "yt_analytics.readonly", google + "devstorage.read-only", google + "apps_reporting_audit.readonly",
            google + "drive/../userinfo.email", google + "drive\u2066.readonly", "private@example.invalid",
            "server:client_id:test", "opaque-bearer-value", "x".repeat(500)
        )) {
            val label = resolve(item, ConsentData.ScopeDetails(id = item, title = "Sign in", description = "Safe"))
            assertEquals(0, label.unverifiedCategory)
            assertNull(label.resource)
            assertNull(label.product)
            assertNull(label.title)
            assertNull(label.description)
        }
    }

    @Test
    fun unknownPermissionsHintOnlyAtPublicProductNotPrivateSuffix() {
        assertEquals("YouTube", resolve(google + "youtube.future").product)
        assertNull(resolve(google + "youtube.future?key=private").product)
        assertNull(resolve(google + "other.future").product)
        assertNull(resolve("youtube.future").product)
    }

    @Test
    fun exactDetailsBeatAliasesAndAliasesMatchInBothDirections() {
        val short = ConsentData.ScopeDetails(id = "email", title = "Read email address")
        val full = ConsentData.ScopeDetails(id = google + "userinfo.email", title = "View email address",
            description = "<b>Includes your primary address</b>")
        assertEquals(short.title, resolve("email", full, short).title)
        assertEquals(full.title, resolve("email", full).title)
        assertEquals(short.title, resolve(google + "userinfo.email", short).title)
        assertEquals("Includes your primary address", resolve("email", full).description)
        assertNull(resolve("profile", short, full).title)
    }

    @Test
    fun unsafeOrBlankProseFallsBackIndependently() {
        for (text in listOf(" ", "\u00a0", "\u200b", "Read\u202e only", "<img src='x'>", "&#x202e;",
            "profile", "name@example.invalid", "client_id: private", "Bearer private", "access_token: private",
            "https://example.invalid/?private",
            "x".repeat(400))) {
            val label = resolve("profile", ConsentData.ScopeDetails(id = "profile", title = text, description = text))
            assertNull(label.title)
            assertNull(label.description)
            assertEquals(key + "userinfo.profile", label.resource)
        }
        val detail = ConsentData.ScopeDetails(id = "email", title = " ", description = "View your primary address")
        assertEquals(detail.description, resolve("email", detail).description)
    }
}

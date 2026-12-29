/*
 * Copyright (C) 2026 lavin33
 * SPDX-License-Identifier: Apache-2.0
 * Written by lavin33, 2026-12-04
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.auth;

import com.google.android.gms.R;

import java.util.regex.Pattern;

/** Display only. Never use a label or a resource key to compare grants. */
final class PermissionLabel {
    private static final String GOOGLE = "https://www.googleapis.com/auth/";
    private static final String RESOURCE = "permission_scope_www.googleapis.com_auth_";
    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9]*(?:\\.[a-z][a-z0-9]*)*");
    private static final Pattern SERVICE = Pattern.compile("[A-Za-z][A-Za-z0-9]{0,63}");
    private static final Pattern MARKUP = Pattern.compile("</?(?:b|strong|i|em|p|ul|li)>|<br ?/?>");
    private static final Pattern PRIVATE = Pattern.compile(
            "[\\p{C}\\p{Zl}\\p{Zp}<>@&=/?#%\\\\{}]|[a-z0-9_-]{24}|[0-9]{6}|[a-z0-9]\\.[a-z0-9]"
                    + "|\\b(?:bearer|(?:access[_ -]?|refresh[_ -]?)?token|password|secret"
                    + "|client[_ -]?id|authorization)\\b",
            Pattern.CASE_INSENSITIVE);

    final String resource;
    final String title;
    final String description;
    final String product;
    final int unverifiedCategory;

    private PermissionLabel(String resource, String title, String description, String product) {
        this(resource, title, description, product, 0);
    }

    private PermissionLabel(String resource, String title, String description, String product, int category) {
        this.resource = resource;
        this.title = title;
        this.description = description;
        this.product = product;
        this.unverifiedCategory = category;
    }

    static PermissionLabel resolve(String service, String item, ConsentData consent) {
        if (!service.startsWith("oauth2:") && !service.startsWith("oauth:")
                && !service.startsWith("audience:server:client_id:")) {
            String key = SERVICE.matcher(item).matches() ? "permission_service_" + item + "_label" : null;
            return new PermissionLabel(key, null, null, null);
        }

        String scope = canonical(item);
        String resource = null;
        String product = null;
        if (scope.equals("openid")) {
            resource = "rvx_review_identity";
        } else if (scope.startsWith(GOOGLE) && scope.length() <= 128) {
            String name = scope.substring(GOOGLE.length());
            int category = privateCategory(name);
            if (category != 0) return new PermissionLabel(null, null, null, null, category);

            // Keep the documented operations visible even if server prose omits them.
            switch (name) {
                case "youtube.force-ssl":
                    return new PermissionLabel("rvx_review_youtube_content", null, null, null);
                case "youtube.channel-memberships.creator":
                    return new PermissionLabel("rvx_review_youtube_members", null, null, null);
                case "youtubepartner-channel-audit":
                    return new PermissionLabel("rvx_review_youtube_audit", null, null, null);
            }

            String suffix = resourceSuffix(name);
            if (suffix != null) {
                resource = RESOURCE + suffix;
                product = productHint(name);
            }
        }

        ConsentData.ScopeDetails details = resource == null ? null : match(consent, item, scope);
        String title = details == null ? null : prose(details.title, 120, details.id);
        String description = details == null ? null : prose(details.description, 360, details.id);
        return new PermissionLabel(resource, title, description, product);
    }

    // These names suggest topics only. Never look up a permission label or server text for them.
    private static int privateCategory(String name) {
        switch (name) {
            case "identity.lateimpersonation": return R.string.rvx_review_topic_identity;
            case "notifications": return R.string.rvx_review_topic_alerts;
            case "accounts.reauth": return R.string.rvx_review_topic_reauthentication;
            case "photos.image.readonly": return R.string.rvx_review_topic_photos;
            case "peopleapi.readonly": return R.string.rvx_review_topic_people;
            case "oauth_integrations": return R.string.rvx_review_topic_connected_apps;
            case "assistant-sdk-prototype": return R.string.rvx_review_topic_assistant;
            default: return 0;
        }
    }

    private static String canonical(String item) {
        switch (item) {
            case "email": return GOOGLE + "userinfo.email";
            case "profile": return GOOGLE + "userinfo.profile";
            default: return item;
        }
    }

    // Resource names flatten separators. Only translate the specific spellings used by these APIs.
    private static String resourceSuffix(String name) {
        switch (name) {
            case "apps/reporting/audit.readonly": return "apps_reporting_audit.readonly";
            case "yt-analytics.readonly": return "yt_analytics.readonly";
            case "yt-analytics-monetary.readonly": return "yt_analytics_monetary.readonly";
            case "devstorage.full_control":
            case "devstorage.read_only":
            case "devstorage.read_write":
            case "siteverification.verify_only":
            case "gcm_for_chrome":
                return name;
            default:
                return NAME.matcher(name).matches() ? name : null;
        }
    }

    // A public namespace is a hint, not evidence of what operations the permission allows.
    private static String productHint(String name) {
        int dot = name.indexOf('.');
        if (dot < 0) return null;
        switch (name.substring(0, dot)) {
            case "youtube": return "YouTube";
            case "drive": return "Google Drive";
            case "gmail": return "Gmail";
            case "calendar": return "Google Calendar";
            default: return null;
        }
    }

    private static ConsentData.ScopeDetails match(ConsentData consent, String item, String scope) {
        if (consent == null) return null;
        ConsentData.ScopeDetails alias = null;
        for (ConsentData.ScopeDetails details : consent.scopes) {
            if (item.equals(details.id)) return details;
            if (details.id != null && scope.equals(canonical(details.id))) alias = details;
        }
        return alias;
    }

    private static String prose(String value, int limit, String id) {
        if (value == null || value.length() > limit) return null;
        String text = MARKUP.matcher(value).replaceAll(" ").replace('\n', ' ').replace('\r', ' ');
        if (PRIVATE.matcher(text).find()) return null;
        text = text.trim();
        if (text.equals(id)) return null;
        for (int index = 0; index < text.length(); index++) {
            if (Character.isLetter(text.charAt(index))) return text;
        }
        return null;
    }
}

/*
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */
package org.microg.gms.auth

internal enum class RequestFamily { OAUTH, ID_TOKEN, SERVER_CODE, WEB_LOGIN, LEGACY_OAUTH, SERVICE }

internal enum class GrantRelation {
    MATCHING, NO_GRANT, OTHER_GRANT, DIFFERENT_CALLER, DIFFERENT_CLIENT, DIFFERENT_DELEGATION,
    DIFFERENT_CLAIMS, DIFFERENT_FAMILY, DIFFERENT_SCOPES, DIFFERENT_SERVICE, REVOKED, UNKNOWN
}

/** Only this projection may enter the local history. A count of 100 means 100 or more distinct scopes. */
internal data class RequestInfo(
    val family: RequestFamily,
    val scopeCount: Int?,
    val delegated: Boolean,
    val relation: GrantRelation
) {
    fun withRelation(value: GrantRelation): RequestInfo = if (value == relation) this else copy(relation = value)
    companion object {
        fun classify(service: String, ordinaryCount: Int?, delegated: Boolean): RequestInfo {
            val family = when {
                ordinaryCount != null -> RequestFamily.OAUTH
                service.startsWith("audience:server:client_id:") -> RequestFamily.ID_TOKEN
                service.startsWith("oauth2:server:") -> RequestFamily.SERVER_CODE
                service.startsWith("weblogin:") -> RequestFamily.WEB_LOGIN
                service.startsWith("oauth:") -> RequestFamily.LEGACY_OAUTH
                else -> RequestFamily.SERVICE
            }
            return RequestInfo(family, ordinaryCount?.coerceAtMost(100), delegated, GrantRelation.UNKNOWN)
        }
    }
}

/**
 * Volatile comparison data, not a permission, token key or diagnostic record. The key already binds all
 * dimensions, so a difference left after comparing the context can only be the service or ordinary scopes.
 * Never attempt to derive dimensions from an old opaque key, or authorize a request from this comparison.
 */
internal class GrantShape(
    val key: String,
    val info: RequestInfo,
    val caller: String,
    val client: String,
    val delegation: String,
    val claims: String
) {
    fun difference(other: GrantShape?): GrantRelation = when {
        other == null -> GrantRelation.OTHER_GRANT
        key == other.key -> GrantRelation.UNKNOWN // A concurrent grant change, not a verified match.
        caller != other.caller -> GrantRelation.DIFFERENT_CALLER
        info.family != other.info.family -> GrantRelation.DIFFERENT_FAMILY
        client != other.client -> GrantRelation.DIFFERENT_CLIENT
        delegation != other.delegation -> GrantRelation.DIFFERENT_DELEGATION
        claims != other.claims -> GrantRelation.DIFFERENT_CLAIMS
        info.family == RequestFamily.OAUTH -> GrantRelation.DIFFERENT_SCOPES
        else -> GrantRelation.DIFFERENT_SERVICE
    }
}

/** Process-local and bounded. A shape is useful only alongside an independently verified account grant. */
internal object RecentRequests {
    private val shapes = object : LinkedHashMap<String, GrantShape>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, GrantShape>?) = size > 64
    }

    @Synchronized
    fun find(key: String): GrantShape? = shapes[key]

    @Synchronized
    fun remember(shape: GrantShape): GrantShape {
        shapes[shape.key] = shape
        return shape
    }
}

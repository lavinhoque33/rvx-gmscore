/*
 * Copyright (C) 2026 lavin33
 * SPDX-License-Identifier: Apache-2.0
 * Written by lavin33, 2026-12-04
 * Modified by lavin33, 2026-12-04
 */
package org.microg.gms.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import org.microg.gms.auth.AuthDecision
import org.microg.gms.auth.AuthEvent
import org.microg.gms.auth.AuthRoute
import org.microg.gms.auth.AuthObservation
import org.microg.gms.auth.AuthSnapshot
import org.microg.gms.auth.GrantRelation
import org.microg.gms.auth.RequestFamily
import org.microg.gms.auth.RequestInfo

class AuthReportTest {
    private val hit = AuthObservation(event = AuthEvent.CACHE_HIT, time = 1800000000123L)
    private val failure = AuthObservation(event = AuthEvent.NETWORK_ERROR, time = 1800000000000L)

    @Test fun cacheHitNeitherClaimsRenewalNorHidesFailure() {
        val snapshot = AuthSnapshot(
            cache = hit, failure = failure, history = listOf(hit, failure)
        )
        assertEquals(
            "latest=CACHE_HIT, successful renewal=none, last renewal failure=NETWORK_ERROR",
            reportAuth(snapshot)
        )
    }

    @Test fun localBlockerDoesNotReplaceNetworkFailureOrExposeHistoryAndTimes() {
        val blocked = AuthObservation(event = AuthEvent.NOT_VISIBLE, time = 1800000000456L)
        val snapshot = AuthSnapshot(
            cache = hit,
            success = 1799999999999L,
            failure = failure,
            history = listOf(blocked, hit, failure),
            available = true
        )
        assertEquals(
            "latest=NOT_VISIBLE, successful renewal=recorded, last renewal failure=NETWORK_ERROR",
            reportAuth(snapshot)
        )
    }

    @Test fun suppressionIsHistoricalOnlyAndDecisionMetadataStaysOnDevice() {
        val suppressed = AuthObservation(AuthEvent.NOTIFICATION_BLOCKED, 1800000000129L)
        val withheld = AuthObservation(
            AuthEvent.TOKEN_WITHHELD, 1800000000128L, AuthDecision(AuthRoute.ACCOUNT_MANAGER, false, true)
        )
        assertEquals(
            "latest=TOKEN_WITHHELD, successful renewal=none, last renewal failure=NETWORK_ERROR, " +
                "past notification=NOTIFICATION_BLOCKED",
            reportAuth(AuthSnapshot(failure = failure, history = listOf(suppressed, withheld, failure)))
        )
        assertEquals(
            "latest=none, successful renewal=none, last renewal failure=none, past notification=NOTIFICATION_BLOCKED",
            reportAuth(AuthSnapshot(history = listOf(suppressed)))
        )
    }

    @Test fun reviewsAreInvisibleInExportsEvenWhenMixedWithAuthenticationOrMisclassified() {
        val baseline = reportAuth(AuthSnapshot(history = listOf(hit)))
        for (event in AuthEvent.entries.filter { it.isReview }) {
            val review = AuthObservation(event, 1800000000789L, AuthDecision(AuthRoute.IDENTITY, true, false))
            assertEquals("none recorded", reportAuth(AuthSnapshot(history = listOf(review))))
            assertEquals("none recorded", reportAuth(AuthSnapshot(latest = review)))
            assertEquals(baseline, reportAuth(AuthSnapshot(history = listOf(review, hit))))
            assertEquals(baseline, reportAuth(AuthSnapshot(failure = review, latest = hit, review = review)))
        }
    }

    @Test fun requestDetailsNeverChangeTheExportEvenOnRenewalFailures() {
        val expected = reportAuth(AuthSnapshot(cache = hit, failure = failure, history = listOf(hit, failure)))
        for (relation in GrantRelation.entries) {
            val request = RequestInfo(RequestFamily.SERVER_CODE, 37, true, relation)
            val decision = AuthDecision(AuthRoute.IDENTITY, false, relation == GrantRelation.MATCHING, request)
            val cached = hit.copy(decision = decision)
            val rejected = failure.copy(decision = decision)
            val snapshot = AuthSnapshot(cache = cached, failure = rejected, history = listOf(cached, rejected))
            assertEquals(expected, reportAuth(snapshot))
        }
    }

    @Test fun missingRecordsAreDistinctFromUnavailableStorage() {
        assertEquals("none recorded", reportAuth(AuthSnapshot()))
        assertEquals("unavailable", reportAuth(AuthSnapshot(available = false)))
    }
}

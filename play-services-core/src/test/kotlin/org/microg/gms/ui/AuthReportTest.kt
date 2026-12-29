/*
 * Copyright (C) 2026 lavin33
 * SPDX-License-Identifier: Apache-2.0
 * Written by lavin33, 2026-12-04
 * Modified by lavin33, 2026-12-04
 */
package org.microg.gms.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import org.microg.gms.auth.AuthEvent
import org.microg.gms.auth.AuthObservation
import org.microg.gms.auth.AuthSnapshot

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

    @Test fun missingRecordsAreDistinctFromUnavailableStorage() {
        assertEquals("none recorded", reportAuth(AuthSnapshot()))
        assertEquals("unavailable", reportAuth(AuthSnapshot(available = false)))
    }
}

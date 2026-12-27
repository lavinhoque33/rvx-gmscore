/*
 * Copyright (C) 2026 lavin33
 * SPDX-License-Identifier: Apache-2.0
 * Written by lavin33, 2026-12-04
 * Modified by lavin33, 2026-12-04
 */
package org.microg.gms.gcm;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.microg.gms.gcm.GcmConstants.ERROR_INVALID_FID;
import static org.microg.gms.gcm.GcmConstants.ERROR_SERVICE_NOT_AVAILABLE;

public class RegisterResponseTest {
    private static RegisterResponse invalid() {
        RegisterResponse response = new RegisterResponse();
        response.status = 400;
        response.error = ERROR_INVALID_FID;
        return response;
    }

    @Test
    public void repeatedInvalidFidStopsAfterOneCleanupAndRetry() throws IOException {
        List<Boolean> attempts = new ArrayList<>();
        RegisterResponse result = RegisterResponse.register("app", "sender", cleanup -> {
            attempts.add(cleanup);
            if (attempts.size() > 3) throw new AssertionError("Repeated retry");
            if (!cleanup) return invalid();
            RegisterResponse deleted = new RegisterResponse();
            deleted.status = 200;
            deleted.deleted = "app";
            return deleted;
        });
        assertEquals(Arrays.asList(false, true, false), attempts);
        assertEquals(ERROR_INVALID_FID, result.error);
    }

    @Test
    public void cleanupTransportFailureTerminatesWithoutRetry() {
        List<Boolean> attempts = new ArrayList<>();
        assertThrows(IOException.class, () -> RegisterResponse.register("app", "sender", cleanup -> {
            attempts.add(cleanup);
            if (cleanup) throw new IOException();
            return invalid();
        }));
        assertEquals(Arrays.asList(false, true), attempts);
    }

    @Test
    public void unrelatedDeletionDoesNotAuthorizeRetry() throws IOException {
        RegisterResponse result = RegisterResponse.register("app", "sender", cleanup -> {
            if (!cleanup) return invalid();
            RegisterResponse response = new RegisterResponse();
            response.status = 200;
            response.deleted = "other";
            return response;
        });
        assertEquals(ERROR_SERVICE_NOT_AVAILABLE, result.error);
    }

    @Test
    public void throttleOnEitherAttemptStopsRecoveryAndRetainsDelay() throws IOException {
        for (boolean throttleCleanup : new boolean[]{false, true}) {
            List<Boolean> attempts = new ArrayList<>();
            RegisterResponse result = RegisterResponse.register("app", "sender", cleanup -> {
                attempts.add(cleanup);
                RegisterResponse response = invalid();
                if (cleanup == throttleCleanup) response.retryAfter = "60";
                return response;
            });
            assertEquals(throttleCleanup ? 2 : 1, attempts.size());
            assertEquals(60, result.retrySeconds(0));
        }
    }

    @Test
    public void nonSuccessStatusCannotSupplyRegistrationOrDeletion() {
        RegisterResponse response = new RegisterResponse();
        response.status = 429;
        response.token = "unexpected";
        response.deleted = "app";
        response.validate();
        assertNull(response.token);
        assertNull(response.deleted);
        assertEquals(ERROR_SERVICE_NOT_AVAILABLE, response.error);
    }

    @Test
    public void retryDateRoundsUpAndMalformedDelayIsIgnored() {
        RegisterResponse response = new RegisterResponse();
        response.retryAfter = "Thu, 01 Jan 1970 00:01:00 GMT";
        assertEquals(2, response.retrySeconds(58999));
        assertEquals(0, response.retrySeconds(60001));
        response.retryAfter = "999999999999999999999";
        assertEquals(-1, response.retrySeconds(0));
        response.retryAfter = "-2";
        assertEquals(-1, response.retrySeconds(0));
    }
}

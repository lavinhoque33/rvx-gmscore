/*
 * Copyright (C) 2026 lavin33
 * SPDX-License-Identifier: Apache-2.0
 * Written by lavin33, 2026-12-04
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.auth;

import org.microg.gms.accountaction.AuthError;

import java.io.IOException;

public final class ConsentPolicy {
    private ConsentPolicy() {}

    public enum Action { REPAIR, RETRY, ASK, DENIED, BAD_REQUEST, INVALID_RESPONSE }

    public static Action action(AuthError error) {
        switch (error.getStatus()) {
            case AuthError.REAUTH:
                return Action.REPAIR;
            case AuthError.CONSENT:
                return Action.ASK;
            case "NetworkError":
            case "ServiceUnavailable":
                return Action.RETRY;
            case "AccessDenied":
            case "ServiceDisabled":
            case "AccountDisabled":
                return Action.DENIED;
            case "AccountNotPresent":
            case "BadRequest":
            case "InvalidScope":
                return Action.BAD_REQUEST;
            default:
                return Action.INVALID_RESPONSE;
        }
    }

    public static boolean hasValue(String value) {
        return value != null && !value.trim().isEmpty();
    }

    interface Permission {
        boolean isGranted();
        void setGranted(boolean granted);
        AuthResponse requestToken(boolean legacy) throws IOException;
    }

    static AuthResponse approve(Permission permission, boolean legacy) throws IOException {
        boolean existing = permission.isGranted();
        boolean success = false;
        try {
            if (!existing) permission.setGranted(true);
            if (!permission.isGranted()) throw AuthError.denied();

            AuthResponse response = permission.requestToken(legacy);
            if (!permission.isGranted()) throw AuthError.denied();
            AuthEvent outcome = AuthPolicy.result(response);
            if (outcome == AuthEvent.CONSENT_REQUIRED) {
                // Keep the challenge for interactive sign-in, never a bearer token or a provisional grant.
                response.auth = null;
                response.grantedScopes = null;
                return response;
            }
            if (outcome != AuthEvent.RENEWED) throw AuthError.invalidResponse();
            success = true;
            return response;
        } finally {
            if (!existing && !success) permission.setGranted(false);
        }
    }
}

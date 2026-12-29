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

    enum Commit { SAVED, INCOMPLETE, DENIED }

    interface Permission {
        Commit commit(AuthResponse response);
        AuthResponse requestToken(boolean legacy) throws IOException;
        void report(AuthEvent result);
    }

    static AuthResponse approve(Permission permission, boolean legacy) throws IOException {
        // Approval is private to this request. Parallel silent requests must not see a provisional grant.
        AuthEvent result = AuthEvent.REVIEW_FAILED;
        try {
            AuthResponse response = permission.requestToken(legacy);
            AuthEvent outcome = AuthPolicy.result(response);
            if (outcome == AuthEvent.REMOTE_CONSENT_REQUIRED) {
                response.auth = null;
                response.grantedScopes = null;
                return response;
            }
            if (outcome != AuthEvent.RENEWED) throw AuthError.invalidResponse();
            Commit commit = permission.commit(response);
            if (commit == Commit.DENIED) throw AuthError.denied();
            result = commit == Commit.SAVED ? AuthEvent.REVIEW_APPROVED : AuthEvent.REVIEW_NOT_SAVED;
            return response;
        } finally {
            permission.report(result);
        }
    }
}

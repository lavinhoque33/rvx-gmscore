/*
 * Copyright (C) 2013-2017 microG Project Team
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * Modified by lavin33, 2026-12-04
 */

package org.microg.gms.gcm;

import org.microg.gms.common.HttpFormClient.ResponseField;
import org.microg.gms.common.HttpFormClient.ResponseHeader;
import org.microg.gms.common.HttpFormClient.ResponseStatusText;
import org.microg.gms.common.HttpFormClient.ResponseStatusCode;

import java.io.IOException;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

import static org.microg.gms.gcm.GcmConstants.ERROR_INVALID_FID;
import static org.microg.gms.gcm.GcmConstants.ERROR_SERVICE_NOT_AVAILABLE;

public class RegisterResponse {
    @ResponseStatusCode
    public int status;
    @ResponseField("Error")
    public String error;
    @ResponseField("token")
    public String token;
    @ResponseHeader("Retry-After")
    public String retryAfter;
    @ResponseField("deleted")
    public String deleted;
    @ResponseStatusText
    public String responseText;

    void validate() {
        if (error != null && error.isEmpty()) error = ERROR_SERVICE_NOT_AVAILABLE;
        if (status != 200 && error == null) error = ERROR_SERVICE_NOT_AVAILABLE;
        if (error != null) {
            token = null;
            deleted = null;
        }
    }

    long retrySeconds(long now) {
        return retrySeconds(retryAfter, now);
    }

    public static long retrySeconds(String retryAfter, long now) {
        if (retryAfter == null) return -1;
        String value = retryAfter.trim();
        try {
            return Math.max(-1L, Long.parseLong(value));
        } catch (NumberFormatException ignored) {
            if (!value.contains(":")) return -1;
        }

        SimpleDateFormat format = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("GMT"));
        format.setLenient(false);
        ParsePosition position = new ParsePosition(0);
        Date date = format.parse(value, position);
        if (date == null || position.getIndex() != value.length()) return -1;
        long remaining = date.getTime() - now;
        return remaining <= 0 ? 0 : 1 + (remaining - 1) / 1000;
    }

    boolean confirmsDeletion(String app, String sender) {
        return error == null && (app.equals(deleted) || app.equals(token)
                || (sender != null && sender.equals(token)) || "".equals(token));
    }

    interface Attempt {
        RegisterResponse send(boolean cleanup) throws IOException;
    }

    static RegisterResponse register(String app, String sender, Attempt attempt) throws IOException {
        RegisterResponse first = attempt.send(false);
        if (!ERROR_INVALID_FID.equals(first.error) || first.throttled()) return first;

        RegisterResponse cleanup = attempt.send(true);
        if (!cleanup.confirmsDeletion(app, sender) || cleanup.throttled()) {
            if (cleanup.error == null) cleanup.error = ERROR_SERVICE_NOT_AVAILABLE;
            return cleanup;
        }

        return attempt.send(false);
    }

    private boolean throttled() {
        return status == 429 || status == 503 || retrySeconds(System.currentTimeMillis()) > 0;
    }
}

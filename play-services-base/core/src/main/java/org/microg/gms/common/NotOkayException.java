// Modified by lavin33, 2026-12-04
package org.microg.gms.common;

import java.io.IOException;

public class NotOkayException extends IOException {
    // Recovery may need the response, but a wrapped exception must never stringify or serialize it.
    private final transient String responseBody;

    public NotOkayException(String responseBody) {
        super("Form request rejected");
        this.responseBody = responseBody;
    }

    public String getResponseBody() {
        return responseBody;
    }
}

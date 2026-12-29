// Modified by lavin33, 2026-12-04
package org.microg.gms.common;

import java.io.IOException;

public class NotOkayException extends IOException {
    // Recovery may need the response, but a wrapped exception must never stringify or serialize it.
    private final transient String responseBody;

    private final int status;

    public NotOkayException(int status, String responseBody) {
        super("Form request rejected");
        this.status = status;
        this.responseBody = responseBody;
    }

    public boolean isTemporary() {
        return status == 408 || status == 429 || (status >= 500 && status < 600);
    }

    public String getResponseBody() {
        return responseBody;
    }
}

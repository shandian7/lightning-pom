package com.lightningpom.ai.controlplane.mcp.client;

import java.io.IOException;

/** Internal stream marker; never carries response bytes or endpoint details. */
final class ResponseTooLargeException extends IOException {

    ResponseTooLargeException() {
        super("response budget exhausted");
    }

    @Override
    public synchronized Throwable fillInStackTrace() {
        return this;
    }
}

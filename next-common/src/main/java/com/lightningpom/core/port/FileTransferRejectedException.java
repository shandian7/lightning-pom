package com.lightningpom.core.port;

import com.lightningpom.protocol.ErrorCode;
import java.util.Objects;

/**
 * A transfer that will not complete, and why.
 *
 * <p>Carries the protocol {@link ErrorCode} rather than only a message so a caller can branch on the reason
 * across versions — the same argument that made {@code ErrorFrame} do it. The distinction that matters here
 * is between "this agent refuses by policy" and "the connection died": the first is a caller's problem to
 * fix, the second is a retry, and conflating them is how an operator ends up re-uploading a file the agent
 * was never going to accept.
 */
public class FileTransferRejectedException extends RuntimeException {

    private final ErrorCode code;

    public FileTransferRejectedException(ErrorCode code, String reason) {
        super(reason);
        this.code = Objects.requireNonNull(code, "code");
    }

    public ErrorCode code() {
        return code;
    }
}

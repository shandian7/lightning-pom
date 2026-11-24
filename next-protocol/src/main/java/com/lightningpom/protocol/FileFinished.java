package com.lightningpom.protocol;

import java.util.Objects;

/**
 * The one terminal frame of a transfer, for better or worse.
 *
 * <p>The design had a separate {@code FILE_FAIL}; it collapsed into this one, because a failure is a terminal
 * state and not a second kind of terminal state. Two messages meaning "this transfer is over" is how a peer
 * ends up waiting for the other one after receiving the first, and a code of {@link ErrorCode#OK} says
 * enough without a boolean agreeing as well.
 */
public record FileFinished(String transferId, ErrorCode code, String detail) implements TransferFrame {

    public FileFinished {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(transferId, "transferId");
        detail = detail == null ? "" : detail;
    }

    public static FileFinished succeeded(String transferId) {
        return new FileFinished(transferId, ErrorCode.OK, "");
    }

    public static FileFinished failed(String transferId, ErrorCode code, String detail) {
        return new FileFinished(transferId, Objects.requireNonNull(code, "code"), detail);
    }

    public boolean succeeded() {
        return code == ErrorCode.OK;
    }
}

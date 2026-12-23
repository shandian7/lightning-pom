package com.lightningpom.core.port;

import com.lightningpom.protocol.ErrorCode;
import java.util.Objects;

/**
 * An abort the platform cannot deliver, and why.
 *
 * <p>Carries the protocol {@link ErrorCode} for the same reason {@link FileTransferRejectedException} does: a
 * caller has to be able to tell "that machine cannot do this" from "this instance is not the one holding it"
 * without parsing prose. The second one is the documented limit of aborting commands while there is no command
 * ledger - the instruction has nowhere to be recorded for another instance to pick up.
 */
public class CommandAbortRefusedException extends RuntimeException {

    private final ErrorCode code;

    public CommandAbortRefusedException(ErrorCode code, String reason) {
        super(reason);
        this.code = Objects.requireNonNull(code, "code");
    }

    public ErrorCode code() {
        return code;
    }
}

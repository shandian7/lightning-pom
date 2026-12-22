package com.lightningpom.protocol;

import java.util.Objects;

/**
 * What a completed deletion names back: the request it answers, and whether the file is gone.
 *
 * <p>A refusal carries the agent's own reason, because "the file was not there" and "the path leaves the
 * root" are different answers and only the machine holding the file can tell them apart. The detail never
 * carries a path of its own - the request already named the path, and the reason is about the rule that
 * refused it rather than about the layout of the machine.
 */
public record FileDeleteResult(String transferId, ErrorCode code, String detail) implements TransferFrame {

    public FileDeleteResult {
        Objects.requireNonNull(transferId, "transferId");
        Objects.requireNonNull(code, "code");
        detail = detail == null ? "" : detail;
        if (transferId.isBlank()) {
            throw new IllegalArgumentException("transferId must not be blank");
        }
    }

    public static FileDeleteResult deleted(String transferId) {
        return new FileDeleteResult(transferId, ErrorCode.OK, "");
    }

    public static FileDeleteResult refused(String transferId, ErrorCode code, String detail) {
        return new FileDeleteResult(transferId, Objects.requireNonNull(code, "code"), detail);
    }

    public boolean succeeded() {
        return code == ErrorCode.OK;
    }
}

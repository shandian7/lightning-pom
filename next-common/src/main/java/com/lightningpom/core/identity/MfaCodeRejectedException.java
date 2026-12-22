package com.lightningpom.core.identity;

/** A submitted TOTP code did not prove possession. {@code replayed} separates "wrong" from "already spent". */
public class MfaCodeRejectedException extends RuntimeException {

    private final boolean replayed;

    public MfaCodeRejectedException(boolean replayed) {
        super(replayed ? "this code has already been used" : "the code is not correct");
        this.replayed = replayed;
    }

    public boolean replayed() {
        return replayed;
    }
}

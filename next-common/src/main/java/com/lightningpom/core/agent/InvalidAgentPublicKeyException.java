package com.lightningpom.core.agent;

/** A registration key that is not a canonical Ed25519 SubjectPublicKeyInfo value. */
public class InvalidAgentPublicKeyException extends IllegalArgumentException {

    public InvalidAgentPublicKeyException() {
        super("publicKey must be a canonical Ed25519 SubjectPublicKeyInfo key encoded as hex");
    }
}

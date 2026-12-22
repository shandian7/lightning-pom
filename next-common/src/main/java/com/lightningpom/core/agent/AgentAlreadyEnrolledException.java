package com.lightningpom.core.agent;

/**
 * A machine tried to enroll with a public key that is already managed somewhere in this platform.
 *
 * <p>Identity here is the key, not the name and not the row id: {@code agent.public_key} carries a unique index
 * precisely so that "who is connecting" has one answer. Re-enrolling the same key under a new code would give it
 * two, and the second one would decide which row a handshake authenticates into.
 *
 * <p>The ordinary way to reach this is not an attack but an accident: a machine reinstalls, is given a fresh
 * code, and keeps the key pair in its data directory. The answer has to name what to do about it — revoke the
 * old agent first — rather than fail with whatever the database happened to say.
 */
public class AgentAlreadyEnrolledException extends RuntimeException {

    public AgentAlreadyEnrolledException(String message) {
        super(message);
    }
}

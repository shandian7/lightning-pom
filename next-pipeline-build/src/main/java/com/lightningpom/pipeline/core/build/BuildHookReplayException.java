package com.lightningpom.pipeline.core.build;

/**
 * A correctly signed build-hook delivery that was already consumed. Distinct from a bad signature: the
 * caller proved it holds the secret, and the answer is "you already sent this", not "you are not who you
 * claim to be".
 */
public class BuildHookReplayException extends RuntimeException {

    public BuildHookReplayException(String message) {
        super(message);
    }
}

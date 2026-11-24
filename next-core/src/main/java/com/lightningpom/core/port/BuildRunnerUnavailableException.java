package com.lightningpom.core.port;

/**
 * No runner can take this build. Four shapes, one HTTP answer (409): the platform will not guess a machine.
 *
 * <p>{@code NO_RUNNER} - the tenant has no connected runner advertising {@code build}; {@code AMBIGUOUS} -
 * several are connected and the request named none; {@code UNKNOWN} - the named id is not a runner of this
 * tenant; {@code OFFLINE} - it is, but it holds no live session right now.
 */
public class BuildRunnerUnavailableException extends RuntimeException {

    public enum Reason {
        NO_RUNNER,
        AMBIGUOUS,
        UNKNOWN,
        OFFLINE
    }

    private final Reason reason;

    public BuildRunnerUnavailableException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}

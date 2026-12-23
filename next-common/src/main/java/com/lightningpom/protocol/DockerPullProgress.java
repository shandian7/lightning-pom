package com.lightningpom.protocol;

import java.util.Objects;

/**
 * One layer's progress inside a pull, streamed while the pull runs.
 *
 * <p>The frame is advisory: a lost one costs a progress bar a tick, never correctness, so it carries no
 * sequence of its own and the result frame is what the control plane waits for. {@code total} is zero when
 * the engine has not reported a size yet.
 */
public record DockerPullProgress(String requestId, String status, long current, long total) {

    public static final int MAX_STATUS_CHARS = 200;

    public DockerPullProgress {
        Objects.requireNonNull(requestId, "requestId");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
        if (status == null) {
            status = "";
        }
        if (status.length() > MAX_STATUS_CHARS) {
            status = status.substring(0, MAX_STATUS_CHARS);
        }
        if (current < 0 || total < 0) {
            throw new IllegalArgumentException("pull progress cannot be negative");
        }
    }
}

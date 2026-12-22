package com.lightningpom.protocol;

import java.util.Objects;

/**
 * The engine was asked and did not answer.
 *
 * <p>Not an {@link ErrorFrame}: the control plane treats an ERROR arriving on the agent endpoint as a
 * protocol violation and closes the session, while a listing that failed is an ordinary outcome the
 * operator needs to read.
 *
 * <p>The reason is a small vocabulary code ({@code ENGINE_UNAVAILABLE}, {@code NOT_FOUND}, {@code UNAUTHORIZED},
 * {@code CONFLICT}, {@code REJECTED}, {@code MANIFEST_UNKNOWN}, {@code BUSY}), never the engine's own message and
 * never a sentence. {@code BUSY} answers a container log open or an exec open while this agent already serves one;
 * it is a capacity answer, not an engine failure, and the caller's next step is to close the session it has. The engine's
 * text can name {@code DOCKER_HOST}, which can carry credentials; the class that failed is the fact worth keeping,
 * and its name is logged on the agent side rather than sent.
 */
public record DockerFailure(String requestId, String reason) {

    public DockerFailure {
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(reason, "reason");
    }
}

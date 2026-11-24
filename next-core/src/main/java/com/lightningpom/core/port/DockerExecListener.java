package com.lightningpom.core.port;

import com.lightningpom.protocol.DockerExecStream;

/**
 * Receives the frames of one interactive exec session.
 *
 * <p>Exactly one of {@link #exit} or {@link #failed} ends a session; after it the gateway delivers no more
 * output, and an output or terminal naming a request id nobody waits on is dropped. The callbacks run on the
 * session's own reader thread, so an implementation forwards to its sink and returns: a listener that blocks
 * holds up every other frame that machine sends.
 *
 * <p>{@code reason} is a short vocabulary code, never a sentence: the agent's own answer ({@code BUSY},
 * {@code ENGINE_UNAVAILABLE}, ...) travels through unchanged, and the control plane adds {@code SESSION_GONE}
 * when the machine's session ended under the process.
 */
public interface DockerExecListener {

    /**
     * One slice of text, already decoded and in the order the process wrote it. {@code stream} says which pipe
     * produced it; the agent splits long engine frames at the protocol's ceiling, never inside a surrogate pair.
     */
    void output(DockerExecStream stream, String text);

    /**
     * The process ended and the engine reported this code. {@link com.lightningpom.protocol.DockerExecExit#UNKNOWN_EXIT_CODE}
     * means the engine no longer knew it - a cancelled attach is often gone before its status can be read.
     */
    void exit(int exitCode);

    /** The session could not continue: the engine refused, the session ended, or a cancel raced the open. */
    void failed(String reason);
}

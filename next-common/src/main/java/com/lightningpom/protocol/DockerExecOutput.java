package com.lightningpom.protocol;

import java.util.Objects;

/**
 * One slice of an exec process's output, decoded as UTF-8.
 *
 * <p>The agent splits an engine frame that is longer than {@link #MAX_TEXT_CHARS} so one output never tests the
 * session's frame ceiling, and it never splits between the two halves of a surrogate pair. The limit is
 * characters rather than bytes for the same reason the log chunk limit is: even when every character is
 * escaped, sixteen thousand of them still fit one frame with the header and JSON punctuation.
 *
 * <p>{@code stream} says which pipe produced the text. Unlike a log stream, exec output is one conversation,
 * so there is no sequence number: the frames for one request arrive in the order the process wrote them.
 */
public record DockerExecOutput(String requestId, DockerExecStream stream, String text) {

    /** Even a control character escapes to six characters, so this stays well under the frame budget. */
    public static final int MAX_TEXT_CHARS = 16_000;

    public DockerExecOutput {
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(stream, "stream");
        Objects.requireNonNull(text, "text");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
        WireText.requireWellFormed(requestId, "requestId");
        if (text.isEmpty()) {
            throw new IllegalArgumentException("exec output must carry text");
        }
        if (text.length() > MAX_TEXT_CHARS) {
            throw new IllegalArgumentException(
                    "exec output may not exceed " + MAX_TEXT_CHARS + " characters, got " + text.length());
        }
        WireText.requireWellFormed(text, "text");
    }
}

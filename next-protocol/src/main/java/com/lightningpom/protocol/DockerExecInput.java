package com.lightningpom.protocol;

import java.util.Objects;

/**
 * Text the operator typed into an exec session, sent to the process's stdin.
 *
 * <p>Terminal input is not prose: escape sequences are how an editor and an arrow key work, so control
 * characters are allowed. The text still has to be well-formed UTF-8, and it is bounded by the same
 * sixteen-thousand-character ceiling as output because it has to fit the same frame.
 */
public record DockerExecInput(String requestId, String text) {

    public static final int MAX_TEXT_CHARS = DockerExecOutput.MAX_TEXT_CHARS;

    public DockerExecInput {
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(text, "text");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
        WireText.requireWellFormed(requestId, "requestId");
        if (text.isEmpty()) {
            throw new IllegalArgumentException("exec input must carry text");
        }
        if (text.length() > MAX_TEXT_CHARS) {
            throw new IllegalArgumentException(
                    "exec input may not exceed " + MAX_TEXT_CHARS + " characters, got " + text.length());
        }
        WireText.requireWellFormed(text, "text");
    }
}

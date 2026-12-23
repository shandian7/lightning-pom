package com.lightningpom.protocol;

import java.nio.charset.StandardCharsets;
import java.util.Objects;

/** An ordered, bounded chunk of command stdout or stderr. */
public record CommandOutput(String commandId, long seq, CommandOutputStream stream, String text, boolean truncated) {

    public static final int MAX_TEXT_CHARS = 16 * 1024;

    public CommandOutput {
        Objects.requireNonNull(commandId, "commandId");
        Objects.requireNonNull(stream, "stream");
        Objects.requireNonNull(text, "text");
        if (seq < 1 || text.length() > MAX_TEXT_CHARS) {
            throw new IllegalArgumentException("command output seq or text size is invalid");
        }
        if (text.getBytes(StandardCharsets.UTF_8).length > MAX_TEXT_CHARS) {
            throw new IllegalArgumentException("command output exceeds 16 KiB");
        }
    }
}

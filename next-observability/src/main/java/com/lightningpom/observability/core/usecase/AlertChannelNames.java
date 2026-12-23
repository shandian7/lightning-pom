package com.lightningpom.observability.core.usecase;

/** The one channel-name rule: trimmed, non-empty, at most 128 characters, no control characters. */
final class AlertChannelNames {

    static final int MAX_CHARS = 128;

    private AlertChannelNames() {}

    static String require(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("a channel name is required");
        }
        String trimmed = name.trim();
        if (trimmed.length() > MAX_CHARS) {
            throw new IllegalArgumentException("a channel name is at most " + MAX_CHARS + " characters");
        }
        if (trimmed.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("a channel name must not contain control characters");
        }
        return trimmed;
    }
}

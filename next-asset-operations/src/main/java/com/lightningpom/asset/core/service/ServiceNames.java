package com.lightningpom.asset.core.service;

/** The one service-name rule: trimmed, non-empty, at most 128 characters, no control characters. */
public final class ServiceNames {

    public static final int MAX_CHARS = 128;

    private ServiceNames() {}

    public static String require(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("a service name is required");
        }
        String trimmed = name.trim();
        if (trimmed.length() > MAX_CHARS) {
            throw new IllegalArgumentException("a service name is at most " + MAX_CHARS + " characters");
        }
        if (trimmed.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("a service name must not contain control characters");
        }
        return trimmed;
    }
}

package com.lightningpom.observability.core.usecase;

/** The one rule-name rule: trimmed, non-empty, at most 128 characters, no control characters. */
final class AlertRuleNames {

    static final int MAX_CHARS = 128;

    private AlertRuleNames() {}

    static String require(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("a rule name is required");
        }
        String trimmed = name.trim();
        if (trimmed.length() > MAX_CHARS) {
            throw new IllegalArgumentException("a rule name is at most " + MAX_CHARS + " characters");
        }
        if (trimmed.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("a rule name must not contain control characters");
        }
        return trimmed;
    }
}

package com.lightningpom.core.observation;

import java.util.Locale;

/** The two resolutions the metric history read exposes (M13a). */
public enum MetricStep {
    RAW("raw"),
    FIVE_MINUTES("5m");

    private final String wireName;

    MetricStep(String wireName) {
        this.wireName = wireName;
    }

    public String wireName() {
        return wireName;
    }

    public static MetricStep parse(String text) {
        if (text == null) {
            throw new IllegalArgumentException("step must be raw or 5m");
        }
        return switch (text.trim().toLowerCase(Locale.ROOT)) {
            case "raw" -> RAW;
            case "5m" -> FIVE_MINUTES;
            default -> throw new IllegalArgumentException("step must be raw or 5m");
        };
    }
}

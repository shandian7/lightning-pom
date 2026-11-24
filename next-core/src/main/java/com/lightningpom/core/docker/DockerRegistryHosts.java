package com.lightningpom.core.docker;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The one shape a registry host may take before it becomes a key in a tenant's table and a lookup on every
 * pull. Docker treats the first path component as a registry only when it contains a dot, a colon or is
 * {@code localhost}; this bound is narrower: host name (or IPv4) with an optional port, nothing else.
 */
public final class DockerRegistryHosts {

    public static final int MAX_CHARS = 255;

    private static final Pattern HOST = Pattern.compile("[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?(:[0-9]{1,5})?");

    private DockerRegistryHosts() {}

    public static String require(String host) {
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("a registry host is required");
        }
        String normalized = host.trim().toLowerCase(Locale.ROOT);
        if (normalized.length() > MAX_CHARS) {
            throw new IllegalArgumentException("a registry host is at most " + MAX_CHARS + " characters");
        }
        if (!HOST.matcher(normalized).matches()) {
            throw new IllegalArgumentException(
                    "a registry host is a host name or address with an optional" + " port, without a scheme or a path");
        }
        return normalized;
    }
}

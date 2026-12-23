package com.lightningpom.protocol;

/**
 * The last probe verdict for one constant service (M15-1). {@link #UNKNOWN} means nobody asked yet, the service
 * is not running, or the probe is {@code NONE}; it is not the same answer as "healthy" and must not be rendered
 * as a green light.
 */
public enum ServiceHealth {
    UNKNOWN,
    HEALTHY,
    UNHEALTHY
}

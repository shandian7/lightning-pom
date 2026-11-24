package com.lightningpom.protocol;

/**
 * What a constant service's liveness probe asks (M15-1). {@link #NONE} is the default: the process is alive
 * and that is all the platform claims. TCP and HTTP are the two shapes that answer "the service accepts work"
 * without the platform learning a second scripting language.
 */
public enum ServiceProbeKind {
    NONE,
    TCP,
    HTTP
}

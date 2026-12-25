package com.lightningpom.protocol;

/** How a service definition starts its process. Each mode has its own launcher. */
public enum ServiceRunMode {
    JAR,
    FILE,
    SCRIPT
}

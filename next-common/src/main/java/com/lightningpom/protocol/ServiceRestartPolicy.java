package com.lightningpom.protocol;

/** When the supervisor is allowed to bring a process back. */
public enum ServiceRestartPolicy {
    ON_FAILURE,
    ALWAYS,
    NEVER
}

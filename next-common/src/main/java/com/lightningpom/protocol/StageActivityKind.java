package com.lightningpom.protocol;

/** Which executor a reported stage belongs to; the platform maps each to its own stage association. */
public enum StageActivityKind {
    /** A build session; {@code targetId} is the build run id sent as {@code BUILD_OPEN.requestId}. */
    BUILD,
    /** A script command; {@code targetId} is the command id sent as {@code COMMAND_DISPATCH_V2.commandId}. */
    SCRIPT
}

package com.lightningpom.core.port;

import com.lightningpom.protocol.CommandOutput;
import com.lightningpom.protocol.CommandResult;

/** Receives explicitly collected command output before the command result is persisted. */
@FunctionalInterface
public interface CommandOutputSink {
    void accept(CommandOutput output);

    default void completed(CommandResult result) {}
}

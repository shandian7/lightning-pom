package com.lightningpom.controlplane.session;

import com.lightningpom.protocol.CommandResult;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * One command dispatch parked on its answer: the future the frame pump completes, and the count of consecutive
 * heartbeats that omitted it. Two omissions call the result lost; one is an ordinary race.
 */
final class PendingCommand {

    final CompletableFuture<CommandResult> answer;
    final AtomicInteger idleReports = new AtomicInteger();

    PendingCommand(CompletableFuture<CommandResult> answer) {
        this.answer = answer;
    }
}

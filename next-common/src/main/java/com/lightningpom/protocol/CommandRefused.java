package com.lightningpom.protocol;

import java.util.Objects;

/**
 * The agent's own refusal to run a command, with the reason it refused.
 *
 * <p>It is a frame of its own rather than a {@link CommandResult} because a result with no exit code already
 * means one thing in this protocol - the command was stopped - and a refusal is a different fact: the machine
 * never started anything. Folding it into a result would give one field two meanings and leave the operator
 * to guess which they are looking at.
 *
 * <p>The refusal is a terminal state, not a failure to reach one. A command the agent refused has an answer,
 * and the answer is that this machine's own policy would not run it. A command that times out has no answer
 * at all, and the difference is the difference between "the machine said no" and "the machine went quiet".
 *
 * <p>The reason is a code rather than a sentence, because the sentence is for the operator and the code is
 * for the control plane, which has to decide what to record and what to refuse next.
 */
public record CommandRefused(String commandId, String code, String field, String reason) {

    public CommandRefused {
        Objects.requireNonNull(commandId, "commandId");
        Objects.requireNonNull(code, "code");
        if (code.isBlank()) {
            throw new IllegalArgumentException("a refusal says why");
        }
        field = field == null ? "" : field;
        reason = reason == null ? "" : reason;
    }
}

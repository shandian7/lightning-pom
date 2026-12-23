package com.lightningpom.core.usecase;

import com.lightningpom.core.script.ScriptRun;
import com.lightningpom.protocol.CommandResult;

/**
 * What one script run produced: the history row it wrote and the command result the machine reported.
 *
 * <p>Both are returned because they answer different questions - the row is what the next reader of the
 * history sees, the result is what the caller who waited on the command sees - and neither can be rebuilt
 * from the other (the row does not store the output digests).
 */
public record ScriptRunOutcome(ScriptRun run, CommandResult result) {}

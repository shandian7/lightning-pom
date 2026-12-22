package com.lightningpom.asset.core.command;

import java.util.List;

/** One poll of a run: the row as it stands now, and the transitions after the caller's cursor. */
public record CommandRunSnapshot(CommandRun run, List<CommandRunEvent> events) {}

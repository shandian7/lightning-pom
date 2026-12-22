package com.lightningpom.core.command;

/** Status, failure reason and exit code of one command run. */
public record CommandRunStatusInfo(CommandRunStatus status, String failureReason, Integer exitCode) {}

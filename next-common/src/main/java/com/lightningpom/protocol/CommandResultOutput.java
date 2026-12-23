package com.lightningpom.protocol;

import java.util.List;

/** Collected output chunks and their truncation flags of one command result. */
public record CommandResultOutput(
        List<CommandOutput> outputs, Boolean outputTruncated, Boolean outputStreamIncomplete) {}

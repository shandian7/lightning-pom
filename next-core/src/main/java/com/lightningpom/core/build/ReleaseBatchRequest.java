package com.lightningpom.core.build;

import java.time.Instant;
import java.util.UUID;

/** Who requested one release batch, when, and its shared pre/post scripts. */
public record ReleaseBatchRequest(UUID preScriptId, UUID postScriptId, String requestedBy, Instant requestedAt) {}

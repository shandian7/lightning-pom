package com.lightningpom.ai.core.mcp;

import java.time.Instant;

/** Last-seen and creation/update instants of one discovered tool. */
public record McpToolTiming(Instant lastSeenAt, Instant createdAt, Instant updatedAt) {}

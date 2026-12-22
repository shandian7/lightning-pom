package com.lightningpom.ai.core.mcp;

import java.time.Instant;

/** The review decision and approval evidence of one discovered tool. */
public record McpToolReview(
        McpServerTool.ReviewStatus reviewStatus,
        McpServerTool.RiskClass riskClass,
        String approvedDefinitionSha256,
        String approvedBy,
        Instant approvedAt) {}

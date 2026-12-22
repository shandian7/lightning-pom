package com.lightningpom.ai.core.mcp;

import static com.lightningpom.ai.core.mcp.McpServerTool.ReviewStatus;
import static com.lightningpom.ai.core.mcp.McpServerTool.RiskClass;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * When a discovered remote tool counts as the one an operator approved.
 *
 * <p>All four conditions are load-bearing and none implies another: a tool can be approved yet since edited
 * (its definition no longer matches the approved digest), can be read-only yet still pending review, and can be
 * reviewed yet absent from the newest discovery - which is what lets a removed tool stop being offered.
 */
class McpServerToolTest {

    private static final String DIGEST = "sha";

    private static McpServerTool tool(boolean present, ReviewStatus review, RiskClass risk, String approvedDigest) {
        return new McpServerTool(
                TenantId.STANDALONE,
                UUID.randomUUID(),
                UUID.randomUUID(),
                "tool",
                null,
                null,
                "{}",
                DIGEST,
                null,
                present,
                review,
                risk,
                approvedDigest,
                "admin",
                Instant.parse("2026-12-01T00:00:00Z"),
                Instant.parse("2026-12-01T00:00:00Z"),
                Instant.parse("2026-12-01T00:00:00Z"),
                Instant.parse("2026-12-01T00:00:00Z"));
    }

    @Test
    void approvedAndCurrentOnlyWhenEveryConditionHolds() {
        assertTrue(
                tool(true, ReviewStatus.APPROVED, RiskClass.READ_ONLY, DIGEST).approvedAndCurrent());
    }

    @Test
    void eachMissingConditionIsEnoughOnItsOwn() {
        assertFalse(
                tool(false, ReviewStatus.APPROVED, RiskClass.READ_ONLY, DIGEST).approvedAndCurrent());
        assertFalse(
                tool(true, ReviewStatus.PENDING, RiskClass.READ_ONLY, DIGEST).approvedAndCurrent());
        assertFalse(
                tool(true, ReviewStatus.BLOCKED, RiskClass.READ_ONLY, DIGEST).approvedAndCurrent());
        assertFalse(tool(true, ReviewStatus.APPROVED, RiskClass.WRITE, DIGEST).approvedAndCurrent());
        assertFalse(tool(true, ReviewStatus.APPROVED, RiskClass.READ_ONLY, "changed")
                .approvedAndCurrent());
        assertFalse(tool(true, ReviewStatus.APPROVED, RiskClass.READ_ONLY, null).approvedAndCurrent());
    }
}

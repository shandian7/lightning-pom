package com.lightningpom.core.system;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The progress face of one upgrade attempt (P2).
 *
 * <p>Platform and agent jobs share this shell; the detail stays where it already lives
 * ({@code upgrade_job}, {@code agent_upgrade}). A platform job has no tenant, an agent job belongs
 * to the tenant that owns the machine - so the tenant column is nullable and the read is scoped by it.
 */
public interface UpgradeJobStore {

    /** One job by id, or empty when the caller may not see it or it does not exist. */
    UpgradeJob find(UUID id);

    /** A tenant's agent jobs, newest first; a platform caller passes {@code null} for platform jobs. */
    List<UpgradeJob> list(String target, String tenantId, int limit);

    void record(UpgradeJob job);

    record UpgradeJob(
            UUID id,
            UpgradeTarget target,
            String tenantId,
            String agentId,
            String fromVersion,
            String toVersion,
            UpgradeStage stage,
            int percent,
            String detail,
            String packageName,
            String packageSha256,
            String createdBy,
            Instant createdAt,
            Instant updatedAt) {}
}

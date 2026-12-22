package com.lightningpom.system.controlplane.api.groups;

/** Grouped fields for the upgrade job view. */
public final class UpgradeJobViewGroups {

    private UpgradeJobViewGroups() {}

    public record JobViewIdentity(String id, String target, String tenantId, String agentId) {}

    public record JobViewProgress(String fromVersion, String toVersion, String stage, int percent, String detail) {}

    public record JobViewBundle(String packageName, String packageSha256) {}

    public record JobViewAudit(String createdBy, String createdAt, String updatedAt, boolean inFlight) {}
}

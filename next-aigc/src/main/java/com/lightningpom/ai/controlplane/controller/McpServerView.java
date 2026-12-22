package com.lightningpom.ai.controlplane.controller;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.lightningpom.ai.controlplane.api.groups.McpServerControllerViewGroups.McpServerViewAudit;
import com.lightningpom.ai.controlplane.api.groups.McpServerControllerViewGroups.McpServerViewAuth;
import com.lightningpom.ai.controlplane.api.groups.McpServerControllerViewGroups.McpServerViewIdentity;
import com.lightningpom.ai.controlplane.api.groups.McpServerControllerViewGroups.McpServerViewToolCounts;
import java.util.List;
import java.util.UUID;

@SuppressWarnings("PMD.ExcessiveParameterList")
public record McpServerView(
        @JsonUnwrapped McpServerViewIdentity identity,
        @JsonUnwrapped McpServerViewAuth auth,
        @JsonUnwrapped McpServerViewAudit audit,
        @JsonUnwrapped McpServerViewToolCounts toolCounts) {
    public McpServerView(
            UUID id,
            String name,
            String description,
            String transport,
            String url,
            boolean enabled,
            int requestTimeoutMillis,
            boolean hasHeaders,
            List<String> headerNames,
            String createdBy,
            long createdAtEpochMillis,
            String updatedBy,
            long updatedAtEpochMillis,
            int totalToolCount,
            int approvedToolCount,
            int pendingToolCount,
            int missingToolCount) {
        this(
                new McpServerViewIdentity(id, name, description, transport, url, enabled, requestTimeoutMillis),
                new McpServerViewAuth(hasHeaders, headerNames),
                new McpServerViewAudit(createdBy, createdAtEpochMillis, updatedBy, updatedAtEpochMillis),
                new McpServerViewToolCounts(totalToolCount, approvedToolCount, pendingToolCount, missingToolCount));
    }

    public UUID id() {
        return identity.id();
    }

    public String name() {
        return identity.name();
    }

    public String description() {
        return identity.description();
    }

    public String transport() {
        return identity.transport();
    }

    public String url() {
        return identity.url();
    }

    public boolean enabled() {
        return identity.enabled();
    }

    public int requestTimeoutMillis() {
        return identity.requestTimeoutMillis();
    }

    public boolean hasHeaders() {
        return auth.hasHeaders();
    }

    public List<String> headerNames() {
        return auth.headerNames();
    }

    public String createdBy() {
        return audit.createdBy();
    }

    public long createdAtEpochMillis() {
        return audit.createdAtEpochMillis();
    }

    public String updatedBy() {
        return audit.updatedBy();
    }

    public long updatedAtEpochMillis() {
        return audit.updatedAtEpochMillis();
    }

    public int totalToolCount() {
        return toolCounts.totalToolCount();
    }

    public int approvedToolCount() {
        return toolCounts.approvedToolCount();
    }

    public int pendingToolCount() {
        return toolCounts.pendingToolCount();
    }

    public int missingToolCount() {
        return toolCounts.missingToolCount();
    }
}

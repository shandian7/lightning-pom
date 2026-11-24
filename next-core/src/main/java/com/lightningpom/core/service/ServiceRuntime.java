package com.lightningpom.core.service;

import com.lightningpom.core.TenantId;
import com.lightningpom.protocol.ServiceActualState;
import com.lightningpom.protocol.ServiceDesiredState;
import com.lightningpom.protocol.ServiceHealth;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * The control plane's mirror of what an agent last reported about one service (M14). It is evidence, not a
 * command: a definition delete and a late report can cross, which is why the table carries no foreign key. The
 * crash timestamps are the agent's sliding window, newest last; the control plane stores them but the agent
 * keeps the window that decides FAILED.
 */
public record ServiceRuntime(
        TenantId tenant,
        UUID serviceId,
        UUID agentId,
        ServiceDesiredState desiredState,
        ServiceActualState actualState,
        Long pid,
        Integer exitCode,
        int restartCount,
        List<Long> crashTimestamps,
        String lastError,
        Instant reportedAt,
        long definitionVersion,
        ServiceHealth health,
        String probeError) {

    public ServiceRuntime {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(serviceId, "serviceId");
        Objects.requireNonNull(agentId, "agentId");
        Objects.requireNonNull(desiredState, "desiredState");
        Objects.requireNonNull(actualState, "actualState");
        Objects.requireNonNull(reportedAt, "reportedAt");
        crashTimestamps = crashTimestamps == null ? List.of() : List.copyOf(crashTimestamps);
        if (restartCount < 0) {
            throw new IllegalArgumentException("restartCount cannot be negative");
        }
        if (definitionVersion < 1) {
            throw new IllegalArgumentException("definitionVersion must be positive");
        }
        health = health == null ? ServiceHealth.UNKNOWN : health;
        if (probeError != null) {
            if (probeError.length() > 512) {
                throw new IllegalArgumentException("probeError is too long");
            }
        }
    }

    /** The M14 shape: a mirror row written before probes existed. */
    public ServiceRuntime(
            TenantId tenant,
            UUID serviceId,
            UUID agentId,
            ServiceDesiredState desiredState,
            ServiceActualState actualState,
            Long pid,
            Integer exitCode,
            int restartCount,
            List<Long> crashTimestamps,
            String lastError,
            Instant reportedAt,
            long definitionVersion) {
        this(
                tenant,
                serviceId,
                agentId,
                desiredState,
                actualState,
                pid,
                exitCode,
                restartCount,
                crashTimestamps,
                lastError,
                reportedAt,
                definitionVersion,
                ServiceHealth.UNKNOWN,
                null);
    }
}

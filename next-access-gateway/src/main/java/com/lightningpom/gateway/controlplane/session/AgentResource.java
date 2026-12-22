package com.lightningpom.gateway.controlplane.session;

import java.time.Instant;
import java.util.UUID;

/**
 * One agent's latest resource reading, as the live sessions report it.
 *
 * <p>The numbers are the ones a sample carries: the CPU percentage, the memory and disk shares, the load and
 * the process count. An agent with no sample is absent from the list rather than present with zeroes, because
 * "no reading" and "a reading of zero" are different facts.
 */
public record AgentResource(
        UUID agentId,
        Instant sampledAt,
        double cpuPercent,
        double memoryUsedRatio,
        double diskUsedRatio,
        double load1,
        int processCount) {

    public AgentResource {
        if (agentId == null || sampledAt == null) {
            throw new IllegalArgumentException("a sample needs an agent and a time");
        }
        if (cpuPercent < 0 || memoryUsedRatio < 0 || diskUsedRatio < 0 || load1 < 0) {
            throw new IllegalArgumentException("resource numbers cannot be negative");
        }
    }
}

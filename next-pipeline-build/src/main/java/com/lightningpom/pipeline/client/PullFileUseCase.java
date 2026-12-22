package com.lightningpom.pipeline.client;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.port.FilePullGateway.FilePull;
import com.lightningpom.core.port.FilePullGateway.Pulled;
import com.lightningpom.core.security.Principal;
import java.time.Instant;

/**
 * Taking one file off one machine.
 *
 * <p>The file channel belongs to the asset-operations service. A release reads the runner's artifact tree
 * through it, and the two entries are two different doors: {@code pull} addresses a managed machine, while
 * {@code pullFromRunner} addresses a runner row - which is not dispatchable and must not be asked for
 * anything but its read-only artifact tree.
 */
public interface PullFileUseCase {

    /** Pulls one file off a managed machine. */
    Pulled pull(Principal caller, TenantId tenant, AgentId id, FilePull pull, Instant now);

    /** Pulls one file off a runner's read-only artifact tree. */
    Pulled pullFromRunner(Principal caller, TenantId tenant, AgentId id, FilePull pull, Instant now);
}

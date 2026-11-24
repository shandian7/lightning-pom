package com.lightningpom.controlplane.application;

import com.lightningpom.core.usecase.ExpireStaleAgentUpgradesUseCase;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * The control plane's own answer to an upgrade that never finished (M15-10).
 *
 * <p>Every instance runs the scan; the row's own status is the lock, so an attempt that is still applying
 * is claimed by exactly one instance and the other moves on. This is the counterpart to the agent's helper:
 * the helper rolls back on a local failure it can see, and this gives up on the attempt it cannot see -
 * without touching the machine, because the control plane cannot tell a broken version from a jittery
 * network.
 */
public final class AgentUpgradeExpiryScheduler {

    private final ExpireStaleAgentUpgradesUseCase expirer;
    private final Duration window;
    private final Clock clock;

    public AgentUpgradeExpiryScheduler(ExpireStaleAgentUpgradesUseCase expirer, Duration window, Clock clock) {
        this.expirer = expirer;
        this.window = window;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${lightningpom.agent.upgrade-expiry-scan-millis:30000}")
    public void scan() {
        tick(clock.instant());
    }

    /** One testable pass. */
    public int tick(Instant now) {
        return expirer.expire(now, window);
    }
}

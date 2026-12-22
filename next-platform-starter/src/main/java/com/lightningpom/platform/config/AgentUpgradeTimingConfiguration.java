package com.lightningpom.platform.config;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The timing the upgrade attempt is watched by, for every service that watches one.
 *
 * <p>The observation window (M15-10) is one number with two readers: the scheduler that gives an attempt
 * up on, and the gateway that sees the machine report arrive on the socket. An attempt that has been
 * applying longer than this is given up on - the platform records the failure and does not roll the
 * machine back, because a version that is broken and a network that is jittering look the same from here.
 */
@Configuration(proxyBeanMethods = false)
public class AgentUpgradeTimingConfiguration {

    @Bean
    public Duration agentUpgradeObservationWindow(
            @Value("${lightningpom.agent.upgrade-timeout-seconds:180}") long seconds) {
        return Duration.ofSeconds(Math.max(1, seconds));
    }
}

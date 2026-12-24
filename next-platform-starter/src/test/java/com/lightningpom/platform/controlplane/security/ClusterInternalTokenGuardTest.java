package com.lightningpom.platform.controlplane.security;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * The cluster half of the internal-token contract: standalone leaves the door open, but a cluster boot with
 * an explicitly declared yet blank token refuses to start instead of exposing {@code /internal/**} to the
 * network. A process that never declared the property (agent, runner) is not gated by this check.
 */
class ClusterInternalTokenGuardTest {

    private final ApplicationContextRunner contextRunner =
            new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(ClusterInternalTokenGuard.class));

    @Test
    void aClusterWithABlankInternalTokenFailsFast() {
        contextRunner
                .withPropertyValues("spring.profiles.active=cluster", "lightningpom.internal.token=")
                .run(context -> {
                    assertNotNull(context.getStartupFailure());
                    Throwable cause = context.getStartupFailure();
                    while (cause.getCause() != null) {
                        cause = cause.getCause();
                    }
                    assertTrue(cause.getMessage().contains("LIGHTNINGPOM_INTERNAL_TOKEN"), cause.getMessage());
                });
    }

    @Test
    void aClusterWithAnInternalTokenStarts() {
        contextRunner
                .withPropertyValues("spring.profiles.active=cluster", "lightningpom.internal.token=cluster-secret")
                .run(context -> assertNull(context.getStartupFailure()));
    }

    @Test
    void standaloneWithABlankTokenStillStarts() {
        contextRunner
                .withPropertyValues("lightningpom.internal.token=")
                .run(context -> assertNull(context.getStartupFailure()));
    }

    @Test
    void aProcessWithoutAnInternalDoorIsNotGated() {
        contextRunner
                .withPropertyValues("spring.profiles.active=cluster")
                .run(context -> assertNull(context.getStartupFailure()));
    }
}

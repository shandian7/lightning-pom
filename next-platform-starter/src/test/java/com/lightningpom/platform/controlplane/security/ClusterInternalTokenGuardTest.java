/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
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

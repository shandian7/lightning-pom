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
package com.lightningpom.platform.config;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The timing the upgrade attempt is watched by, for every service that watches one.
 *
 * <p>The observation window is one number with two readers: the scheduler that gives an attempt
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

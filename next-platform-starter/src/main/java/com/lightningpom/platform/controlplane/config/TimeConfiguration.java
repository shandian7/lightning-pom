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
package com.lightningpom.platform.controlplane.config;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The one time source the control plane reads.
 *
 * <p>{@code Instant.now()} scattered through controllers makes audit timestamps and timeout judgements
 * untestable: a test that wants to answer "what did this endpoint record at that moment" can only wait.
 * Every class that needs the time takes this {@link Clock} through its constructor instead, and the
 * {@code TimeSourceInventoryTest} keeps the direct call from coming back - the controller package must
 * carry none at all, and the other modules' remaining counts sit behind a ratchet that only shrinks.
 *
 * <p>UTC on purpose: the platform stores {@code Instant}s throughout, so a zone-aware clock would only
 * invite zone-dependent judgements behind a type that has already thrown the zone away.
 */
@Configuration(proxyBeanMethods = false)
public class TimeConfiguration {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}

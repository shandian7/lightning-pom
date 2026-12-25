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
package com.lightningpom.asset.core.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.TenantId;
import com.lightningpom.protocol.ServiceProbe;
import com.lightningpom.protocol.ServiceRestartPolicy;
import com.lightningpom.protocol.ServiceRunMode;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The record a run renders from and the agent caches.
 *
 * <p>Two defaults are decisions rather than conveniences: a definition written before probes existed must read
 * as "no probe" rather than as a null a template has to branch on, and a version below one cannot be a row this
 * control plane wrote.
 */
class ServiceDefinitionTest {

    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");

    private static ServiceDefinition definition(ServiceRunMode mode, long version) {
        return new ServiceDefinition(
                UUID.randomUUID(),
                TenantId.STANDALONE,
                UUID.randomUUID(),
                "worker",
                mode,
                null,
                null,
                null,
                null,
                null,
                "/srv/worker",
                null,
                ServiceRestartPolicy.NEVER,
                false,
                1_000_000,
                3,
                null,
                version,
                "tester",
                NOW,
                "tester",
                NOW);
    }

    @Test
    void aWrittenBeforeProbesExistedReadsAsNoProbeRatherThanNull() {
        assertFalse(definition(ServiceRunMode.JAR, 1).probe().enabled());
        assertEquals(
                ServiceProbe.none().kind(),
                definition(ServiceRunMode.FILE, 1).probe().kind());
    }

    @Test
    void refusesAVersionThatCannotBeARowThisPlaneWrote() {
        assertThrows(IllegalArgumentException.class, () -> definition(ServiceRunMode.SCRIPT, 0));
    }

    @Test
    void refusesADefinitionWithNoIdentityOrWorkingDirectory() {
        assertThrows(
                NullPointerException.class,
                () -> new ServiceDefinition(
                        null,
                        TenantId.STANDALONE,
                        UUID.randomUUID(),
                        "worker",
                        ServiceRunMode.JAR,
                        null,
                        null,
                        null,
                        null,
                        null,
                        "/srv/worker",
                        null,
                        ServiceRestartPolicy.NEVER,
                        false,
                        1,
                        1,
                        null,
                        1,
                        "tester",
                        NOW,
                        "tester",
                        NOW));
        assertThrows(
                NullPointerException.class,
                () -> new ServiceDefinition(
                        UUID.randomUUID(),
                        TenantId.STANDALONE,
                        UUID.randomUUID(),
                        "worker",
                        ServiceRunMode.JAR,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        ServiceRestartPolicy.NEVER,
                        false,
                        1,
                        1,
                        null,
                        1,
                        "tester",
                        NOW,
                        "tester",
                        NOW));
    }
}

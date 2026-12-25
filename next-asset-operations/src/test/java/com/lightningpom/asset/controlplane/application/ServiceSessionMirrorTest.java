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
package com.lightningpom.asset.controlplane.application;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.protocol.ServiceActualState;
import com.lightningpom.protocol.ServiceDesiredState;
import com.lightningpom.protocol.ServiceRuntimeReport;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ServiceSessionMirrorTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final AgentId AGENT = AgentId.random();

    @Test
    void bothHooksRunOnTheExecutorAndNothingReachesTheReaderThread() {
        List<String> calls = new ArrayList<>();
        ServiceSessionMirror mirror = new ServiceSessionMirror(
                (tenant, agentId) -> calls.add("reconcile " + tenant + " " + agentId),
                (tenant, report) -> calls.add("report " + report.serviceId()),
                Runnable::run);

        ServiceRuntimeReport report = report();
        mirror.authenticated(TENANT, AGENT);
        mirror.runtimeReport(TENANT, report);

        assertEquals(2, calls.size());
        assertEquals("reconcile " + TENANT + " " + AGENT, calls.getFirst());
        assertEquals("report " + report.serviceId(), calls.getLast());
    }

    @Test
    void aFailingHookIsLoggedInsteadOfBreakingTheSession() {
        ServiceSessionMirror mirror = new ServiceSessionMirror(
                (tenant, agentId) -> {
                    throw new IllegalStateException("the snapshot is half-delivered");
                },
                (tenant, report) -> {
                    throw new IllegalStateException("the mirror write failed");
                },
                Runnable::run);

        assertDoesNotThrow(() -> mirror.authenticated(TENANT, AGENT));
        assertDoesNotThrow(() -> mirror.runtimeReport(TENANT, report()));
        assertDoesNotThrow(mirror::close);
    }

    private static ServiceRuntimeReport report() {
        return new ServiceRuntimeReport(
                UUID.randomUUID().toString(),
                AGENT.toString(),
                ServiceDesiredState.RUNNING,
                ServiceActualState.RUNNING,
                42L,
                null,
                0,
                List.of(),
                null,
                Instant.now().toEpochMilli(),
                1);
    }
}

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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.system.UpgradeJobStore;
import com.lightningpom.core.system.UpgradeStage;
import com.lightningpom.core.system.UpgradeTarget;
import com.lightningpom.system.controlplane.application.UpgradeJobService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Reading one agent upgrade job is the REVOKE_AGENT judgement, not a weaker check because an id is in the path. */
class UpgradeJobServiceViewTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final TenantId OTHER = new TenantId(UUID.randomUUID());
    private static final Instant NOW = Instant.parse("2026-12-09T10:00:00Z");
    private static final UUID JOB = UUID.randomUUID();
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void anOperatorWithoutRevokeAgentCannotReadAnAgentJob() {
        UpgradeJobService service = service(new HashSet<>());

        assertThrows(AuthorizationException.class, () -> service.view(caller(Role.OPERATOR, TENANT), JOB));
    }

    @Test
    void anOwnerInTheJobsTenantReadsIt() {
        UpgradeJobService service = service(new HashSet<>());

        assertEquals(
                JOB.toString(), service.view(caller(Role.OWNER, TENANT), JOB).id());
    }

    @Test
    void anOwnerOfAnotherTenantIsRefused() {
        UpgradeJobService service = service(new HashSet<>());

        assertThrows(AuthorizationException.class, () -> service.view(caller(Role.OWNER, OTHER), JOB));
    }

    @Test
    void aPlatformAdministratorReadsAnAgentJobFromAnyTenant() {
        UUID admin = UUID.randomUUID();
        UpgradeJobService service = service(new HashSet<>(Set.of(admin)));

        assertEquals(
                JOB.toString(),
                service.view(new Principal(admin.toString(), OTHER, Set.of(Role.OBSERVER)), JOB)
                        .id());
    }

    private static UpgradeJobService service(Set<UUID> platformAdmins) {
        UpgradeJobStore store = new UpgradeJobStore() {
            @Override
            public UpgradeJob find(UUID id) {
                return JOB.equals(id) ? job() : null;
            }

            @Override
            public List<UpgradeJob> list(String target, String tenantId, int limit) {
                return List.of(job());
            }

            @Override
            public void record(UpgradeJob job) {
                throw new UnsupportedOperationException();
            }

            private UpgradeJob job() {
                return new UpgradeJob(
                        JOB,
                        UpgradeTarget.AGENT,
                        TENANT.toString(),
                        UUID.randomUUID().toString(),
                        "1.0.0",
                        "1.1.0",
                        UpgradeStage.DOWNLOADING,
                        10,
                        "",
                        "agent.zip",
                        "a".repeat(64),
                        "operator-1",
                        NOW,
                        NOW);
            }
        };
        PlatformAdminStore admins = new PlatformAdminStore() {
            @Override
            public boolean exists(UUID userId) {
                return platformAdmins.contains(userId);
            }

            @Override
            public List<UUID> list() {
                return List.copyOf(platformAdmins);
            }

            @Override
            public void grant(UUID userId, String actor, Instant now) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void revokeUnlessLast(UUID userId) {
                throw new UnsupportedOperationException();
            }
        };
        return new UpgradeJobService(store, admins, CLOCK);
    }

    private static Principal caller(Role role, TenantId tenant) {
        return new Principal(UUID.randomUUID().toString(), tenant, Set.of(role));
    }
}

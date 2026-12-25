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
package com.lightningpom.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.protocol.SwarmServiceSpec;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * Whole-service creates and rewrites: a distinct verb for each, the engine's id returned, and no customer
 * content in the chain.
 *
 * <p>The spec is where an operator's environment values and command live. A chain that recorded the spec
 * would leak those into an append-only record nobody can redact, so this test pins that the detail holds only
 * the service id and name - and that create and update do not collapse into one generic verb.
 */
class UpsertSwarmServiceUseCaseTest {

    private static final TenantId TENANT = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000f1"));
    private static final AgentId AGENT = new AgentId(UUID.fromString("00000000-0000-0000-0000-0000000000f2"));
    private static final Instant NOW = Instant.ofEpochMilli(1_700_000_200_000L);
    private static final Principal OWNER = new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OWNER));
    private static final Principal OPERATOR =
            new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OPERATOR));
    private static final Principal OBSERVER =
            new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OBSERVER));

    private static SwarmServiceSpec spec() {
        return new SwarmServiceSpec(
                "web",
                SwarmServiceSpec.SwarmServiceMode.REPLICATED,
                3,
                "nginx:1.27",
                null,
                null,
                null,
                List.of("SECRET_VALUE=do-not-log"),
                null,
                null,
                null,
                null,
                null);
    }

    @Test
    void aCreateWritesCreateAndReturnsTheEngineId() {
        RecordingAudit audit = new RecordingAudit();
        RecordingGateway gateway = new RecordingGateway();
        UpsertSwarmServiceUseCase useCase =
                new UpsertSwarmServiceUseCase(new Agents(), gateway, audit, NoTransactionUnitOfWork.INSTANCE);

        String id = useCase.upsert(OWNER, TENANT, AGENT, spec(), null, 0L, NOW);

        assertEquals("svc-new", id, "the id the engine assigned is the one handed back");
        assertEquals(1, audit.events.size());
        AuditEvent event = audit.events.getFirst();
        assertEquals("docker.swarm.service.create", event.action());
        assertEquals("agent/" + AGENT, event.target());
        assertTrue(event.detail().contains("service=svc-new"));
        assertTrue(event.detail().contains("name=web"));
        assertFalse(event.detail().contains("SECRET_VALUE"), "env values never enter the chain");
        assertEquals(true, gateway.create);
        assertEquals(null, gateway.serviceId);
    }

    @Test
    void anUpdateWritesUpdateAndCarriesTheVersion() {
        RecordingAudit audit = new RecordingAudit();
        RecordingGateway gateway = new RecordingGateway();
        UpsertSwarmServiceUseCase useCase =
                new UpsertSwarmServiceUseCase(new Agents(), gateway, audit, NoTransactionUnitOfWork.INSTANCE);

        String id = useCase.upsert(OPERATOR, TENANT, AGENT, spec(), "svc-1", 7L, NOW);

        assertEquals("svc-1", id);
        assertEquals("docker.swarm.service.update", audit.events.getFirst().action());
        assertEquals(false, gateway.create);
        assertEquals(7L, gateway.version);
        assertEquals("svc-1", gateway.serviceId);
    }

    @Test
    void anObserverCannotUpsertAndNothingReachesTheEngine() {
        RecordingGateway gateway = new RecordingGateway();
        UpsertSwarmServiceUseCase useCase = new UpsertSwarmServiceUseCase(
                new Agents(), gateway, new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);
        assertThrows(
                AuthorizationException.class, () -> useCase.upsert(OBSERVER, TENANT, AGENT, spec(), null, 0L, NOW));
        assertEquals(0, gateway.calls, "no frame was sent for a caller who may not manage the cluster's services");
    }

    @Test
    void theActionIsTheTwoLevelServiceOne() {
        assertEquals(Action.MANAGE_DOCKER_SWARM_SERVICE, UpsertSwarmServiceUseCase.ACTION);
        assertEquals("docker.swarm.service.create", UpsertSwarmServiceUseCase.verb(true));
        assertEquals("docker.swarm.service.update", UpsertSwarmServiceUseCase.verb(false));
    }

    @Test
    void aFailedAppendCountsAGapButKeepsTheChange() {
        AuditGapCounter gaps = new AuditGapCounter();
        RecordingGateway gateway = new RecordingGateway();
        UpsertSwarmServiceUseCase useCase =
                new UpsertSwarmServiceUseCase(new Agents(), gateway, new RecordingAudit(), broken(), gaps);
        String id = useCase.upsert(OWNER, TENANT, AGENT, spec(), "svc-1", 7L, NOW);
        assertEquals("svc-1", id, "the engine accepted the change even though the chain lost the row");
        assertEquals(1, gaps.count(), "the loss is counted rather than swallowed");
    }

    private static UnitOfWork broken() {
        return new UnitOfWork() {
            @Override
            public <T> T run(Supplier<T> work) {
                throw new IllegalStateException("the database is gone");
            }
        };
    }

    private static final class Agents extends StubAgentStore {
        Agents() {
            super(new AgentRecord(AGENT, TENANT, "edge-1", "00", "1.0", NOW, NOW, null));
        }
    }

    private static final class RecordingGateway extends StubDockerSwarmGateway {
        int calls;
        boolean create;
        String serviceId;
        SwarmServiceSpec spec;
        long version;

        @Override
        public String upsertService(AgentRecord agent, SwarmServiceSpec spec, String serviceId, long version) {
            calls++;
            this.create = serviceId == null;
            this.serviceId = serviceId;
            this.spec = spec;
            this.version = version;
            return serviceId == null ? "svc-new" : serviceId;
        }
    }
}

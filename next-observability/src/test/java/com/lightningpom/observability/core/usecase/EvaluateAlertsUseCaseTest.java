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
package com.lightningpom.observability.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.alert.AlertLeaseStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.service.ServiceRuntime;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.observability.core.alert.AlertDelivery;
import com.lightningpom.observability.core.alert.AlertDeliveryStatus;
import com.lightningpom.observability.core.alert.AlertDeliveryStore;
import com.lightningpom.observability.core.alert.AlertEvent;
import com.lightningpom.observability.core.alert.AlertEventState;
import com.lightningpom.observability.core.alert.AlertRule;
import com.lightningpom.observability.core.alert.AlertRuleParams;
import com.lightningpom.observability.core.alert.AlertRuleStore;
import com.lightningpom.observability.core.alert.AlertRuleType;
import com.lightningpom.observability.core.alert.AlertSeverity;
import com.lightningpom.observability.core.alert.AlertSnapshot;
import com.lightningpom.observability.core.alert.AlertState;
import com.lightningpom.observability.core.alert.AlertStateStore;
import com.lightningpom.observability.core.alert.AlertStateValue;
import com.lightningpom.protocol.FileDirection;
import com.lightningpom.protocol.ServiceActualState;
import com.lightningpom.protocol.ServiceDesiredState;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class EvaluateAlertsUseCaseTest {

    private static final Instant NOW = Instant.parse("2026-11-16T17:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;

    private final Rules rules = new Rules();
    private final States states = new States();
    private final Leases leases = new Leases();
    private final List<AlertEvent> events = new ArrayList<>();

    @Test
    void aStaleAgentFiresOnceAndResolvesAfterTwoCleanPasses() {
        AlertRule rule = rules.add(new AlertRuleParams.AgentStale(10), AlertRuleType.AGENT_STALE, 2);
        AgentRecord stale = agent(NOW.minusSeconds(900));
        EvaluateAlertsUseCase evaluator = evaluator(snapshotOf(List.of(stale)));

        assertEquals(1, evaluator.evaluateDue(NOW, "i-1"));
        assertEquals(1, events.size());
        assertEquals(AlertEventState.FIRING, events.getFirst().state());
        assertEquals(
                AlertStateValue.FIRING,
                states.find(rule, stale.id().value().toString()).state());

        AgentRecord fresh = agent(NOW.minusSeconds(60));
        evaluator = evaluator(snapshotOf(List.of(fresh)));
        evaluator.evaluateDue(NOW.plusSeconds(60), "i-1");
        assertEquals(
                AlertStateValue.FIRING,
                states.find(rule, stale.id().value().toString()).state());
        assertEquals(1, states.find(rule, stale.id().value().toString()).consecutiveClean());

        evaluator.evaluateDue(NOW.plusSeconds(120), "i-1");
        assertEquals(AlertEventState.RESOLVED, events.getLast().state());
        assertTrue(states.find(rule, stale.id().value().toString()) == null);
    }

    @Test
    void aSilencedRuleStillWritesTheEventButQueuesNoDelivery() {
        // Silence presses delivery only - the event and the state must still advance, which is what the API
        // has always promised and what the implementation finally made true.
        AlertRule rule =
                rules.add(new AlertRuleParams.AgentStale(10), AlertRuleType.AGENT_STALE, 2, NOW.plusSeconds(3600));
        AgentRecord stale = agent(NOW.minusSeconds(900));
        Deliveries deliveries = new Deliveries();

        evaluator(snapshotOf(List.of(stale)), deliveries).evaluateDue(NOW, "i-1");

        assertEquals(1, events.size(), "the firing event is still recorded");
        assertEquals(AlertEventState.FIRING, events.getFirst().state());
        assertEquals(
                AlertStateValue.FIRING,
                states.find(rule, stale.id().value().toString()).state(),
                "the state still advances");
        assertTrue(deliveries.rows.isEmpty(), "no delivery is queued while the rule is silenced");
    }

    @Test
    void anExpiredSilenceQueuesTheDeliveryAgain() {
        AlertRule rule =
                rules.add(new AlertRuleParams.AgentStale(10), AlertRuleType.AGENT_STALE, 2, NOW.minusSeconds(60));
        AgentRecord stale = agent(NOW.minusSeconds(900));
        Deliveries deliveries = new Deliveries();

        evaluator(snapshotOf(List.of(stale)), deliveries).evaluateDue(NOW, "i-1");

        assertEquals(1, events.size());
        assertFalse(deliveries.rows.isEmpty(), "a silence in the past no longer suppresses delivery");
    }

    @Test
    void aStillFiringRuleRepeatsOnlyAfterItsRepeatMinutes() {
        // repeatMinutes is 60 in the fixture. A target that never left FIRING must not notify every 30s tick,
        // and must notify again once the interval has passed - the gap now closed.
        AlertRule rule = rules.add(new AlertRuleParams.AgentStale(10), AlertRuleType.AGENT_STALE, 2);
        AgentRecord stale = agent(NOW.minusSeconds(900));

        evaluator(snapshotOf(List.of(stale))).evaluateDue(NOW, "i-1");
        assertEquals(1, events.size(), "the first firing is one event");

        // Half way through the interval: still firing, no new event.
        evaluator(snapshotOf(List.of(stale))).evaluateDue(NOW.plusSeconds(1800), "i-1");
        assertEquals(1, events.size(), "a repeat inside the interval is suppressed");

        // Past the interval: one more FIRING event for the same target.
        evaluator(snapshotOf(List.of(stale))).evaluateDue(NOW.plusSeconds(3660), "i-1");
        assertEquals(2, events.size(), "the repeat notification is recorded once the interval passes");
        assertEquals(AlertEventState.FIRING, events.getLast().state());
        assertEquals(
                AlertStateValue.FIRING,
                states.find(rule, stale.id().value().toString()).state(),
                "the repeat does not reset the state");
    }

    @Test
    void unknownDataKeepsTheFiringStateAndWritesNoEvent() {
        AlertRule rule = rules.add(new AlertRuleParams.TransferStalled(10), AlertRuleType.TRANSFER_STALLED, 2);
        TransferLedger.Transfer stalled = transfer("t1", NOW.minusSeconds(300));
        states.upsert(new AlertState(
                TENANT,
                rule.id(),
                "t1",
                AlertStateValue.FIRING,
                NOW.minusSeconds(600),
                "5",
                "10",
                false,
                NOW.minusSeconds(60),
                "i-1",
                0));
        int before = events.size();

        EvaluateAlertsUseCase evaluator = evaluator(new AlertSnapshot(
                TENANT,
                NOW,
                List.of(),
                List.of(new TransferLedger.RecentTransfer(stalled, false)),
                false,
                List.of(),
                List.of(),
                true,
                List.of(),
                true));
        evaluator.evaluateDue(NOW, "i-1");

        AlertState state = states.find(rule, "t1");
        assertEquals(AlertStateValue.FIRING, state.state());
        assertTrue(state.dataUntrusted());
        assertEquals(before, events.size());
    }

    @Test
    void aFailedServiceFiresAndResolvesOnlyAfterItLeavesFailed() {
        AlertRule rule = rules.add(new AlertRuleParams.ServiceFailed(), AlertRuleType.SERVICE_FAILED, 2);
        UUID serviceId = UUID.randomUUID();
        UUID agentId = UUID.randomUUID();

        EvaluateAlertsUseCase evaluator =
                evaluator(serviceSnapshot(List.of(runtime(serviceId, agentId, ServiceActualState.FAILED)), true));
        evaluator.evaluateDue(NOW, "i-1");
        assertEquals(1, events.size());
        assertEquals(AlertEventState.FIRING, events.getFirst().state());
        assertEquals(serviceId.toString(), events.getFirst().targetKey());
        assertEquals(
                AlertStateValue.FIRING, states.find(rule, serviceId.toString()).state());

        evaluator = evaluator(serviceSnapshot(List.of(runtime(serviceId, agentId, ServiceActualState.RUNNING)), true));
        evaluator.evaluateDue(NOW.plusSeconds(60), "i-1");
        assertEquals(
                AlertStateValue.FIRING, states.find(rule, serviceId.toString()).state());
        assertEquals(1, states.find(rule, serviceId.toString()).consecutiveClean());

        evaluator.evaluateDue(NOW.plusSeconds(120), "i-1");
        assertEquals(AlertEventState.RESOLVED, events.getLast().state());
        assertTrue(states.find(rule, serviceId.toString()) == null);
    }

    @Test
    void anIncompleteServiceScanKeepsTheFiringStateAndWritesNoEvent() {
        AlertRule rule = rules.add(new AlertRuleParams.ServiceFailed(), AlertRuleType.SERVICE_FAILED, 2);
        UUID serviceId = UUID.randomUUID();
        states.upsert(new AlertState(
                TENANT,
                rule.id(),
                serviceId.toString(),
                AlertStateValue.FIRING,
                NOW.minusSeconds(600),
                "FAILED",
                "FAILED",
                false,
                NOW.minusSeconds(60),
                "i-1",
                0));
        int before = events.size();

        evaluator(serviceSnapshot(List.of(), false)).evaluateDue(NOW, "i-1");

        AlertState state = states.find(rule, serviceId.toString());
        assertEquals(AlertStateValue.FIRING, state.state());
        assertTrue(state.dataUntrusted());
        assertEquals(before, events.size());
    }

    @Test
    void aLeaseThatAnotherInstanceHoldsSkipsTheTenant() {
        rules.add(new AlertRuleParams.AgentStale(10), AlertRuleType.AGENT_STALE, 2);
        leases.claimable = false;

        assertEquals(
                0, evaluator(snapshotOf(List.of(agent(NOW.minusSeconds(900))))).evaluateDue(NOW, "i-2"));
        assertTrue(events.isEmpty());
    }

    private EvaluateAlertsUseCase evaluator(AlertSnapshot snapshot) {
        return evaluator(snapshot, new Deliveries());
    }

    private EvaluateAlertsUseCase evaluator(AlertSnapshot snapshot, Deliveries deliveries) {
        DeliverAlertsUseCase deliver = new DeliverAlertsUseCase(deliveries, null, null, null, states, rules);
        return new EvaluateAlertsUseCase(
                rules,
                states,
                leases,
                (tenant, now) -> snapshot,
                deliveries,
                deliver,
                NoTransactionUnitOfWork.INSTANCE);
    }

    private static AlertSnapshot snapshotOf(List<AgentRecord> agents) {
        return new AlertSnapshot(TENANT, NOW, agents, List.of(), true, List.of(), List.of(), true, List.of(), true);
    }

    private static AlertSnapshot serviceSnapshot(List<ServiceRuntime> services, boolean complete) {
        return new AlertSnapshot(
                TENANT, NOW, List.of(), List.of(), true, List.of(), List.of(), true, List.of(), true, List.of(),
                services, complete);
    }

    private static ServiceRuntime runtime(UUID serviceId, UUID agentId, ServiceActualState actual) {
        return new ServiceRuntime(
                TENANT,
                serviceId,
                agentId,
                ServiceDesiredState.RUNNING,
                actual,
                123L,
                actual == ServiceActualState.FAILED ? 1 : null,
                actual == ServiceActualState.FAILED ? 5 : 0,
                List.of(NOW.toEpochMilli()),
                actual == ServiceActualState.FAILED ? "crashed five times" : null,
                NOW,
                1);
    }

    private static AgentRecord agent(Instant lastSeen) {
        return new AgentRecord(
                AgentId.random(),
                TENANT,
                "agent",
                "key-" + UUID.randomUUID(),
                "1.0",
                NOW.minusSeconds(3600),
                lastSeen,
                null,
                SubjectKind.AGENT);
    }

    private static TransferLedger.Transfer transfer(String id, Instant progressAt) {
        return new TransferLedger.Transfer(
                id,
                TENANT,
                AgentId.random(),
                FileDirection.PUSH,
                "digest",
                10,
                "sha",
                TransferLedger.State.IN_FLIGHT,
                0,
                "",
                NOW.minusSeconds(3600),
                progressAt,
                progressAt);
    }

    private static final class Rules implements AlertRuleStore {

        private final Map<UUID, AlertRule> rows = new LinkedHashMap<>();

        AlertRule add(AlertRuleParams params, AlertRuleType type, int resolveAfterClean) {
            return add(params, type, resolveAfterClean, null);
        }

        AlertRule add(AlertRuleParams params, AlertRuleType type, int resolveAfterClean, Instant silentUntil) {
            AlertRule rule = new AlertRule(
                    UUID.randomUUID(),
                    TENANT,
                    "rule",
                    type,
                    AlertSeverity.WARNING,
                    true,
                    params,
                    60,
                    resolveAfterClean,
                    true,
                    silentUntil,
                    List.of(UUID.randomUUID()),
                    List.of(UUID.randomUUID()),
                    "operator",
                    NOW,
                    "operator",
                    NOW);
            rows.put(rule.id(), rule);
            return rule;
        }

        @Override
        public PageResult<AlertRule> page(TenantId tenant, PageRequest request) {
            return PageResult.of(List.copyOf(rows.values()), rows.size(), request);
        }

        @Override
        public Optional<AlertRule> find(TenantId tenant, UUID id) {
            return Optional.ofNullable(rows.get(id));
        }

        @Override
        public List<AlertRule> listEnabled(TenantId tenant) {
            return List.copyOf(rows.values());
        }

        @Override
        public void create(AlertRule rule) {
            rows.put(rule.id(), rule);
        }

        @Override
        public void update(AlertRule rule) {
            rows.put(rule.id(), rule);
        }

        @Override
        public boolean delete(TenantId tenant, UUID id) {
            return rows.remove(id) != null;
        }

        @Override
        public boolean referencedByRules(TenantId tenant, UUID channelId) {
            return false;
        }

        @Override
        public void silence(TenantId tenant, UUID id, Instant silentUntil, String updatedBy, Instant now) {}

        @Override
        public Summary summary(TenantId tenant) {
            List<AlertRule> visible = rows.values().stream()
                    .filter(rule -> rule.tenant().equals(tenant))
                    .toList();
            return new Summary(
                    visible.size(),
                    (int) visible.stream().filter(AlertRule::enabled).count(),
                    (int) visible.stream()
                            .filter(rule -> rule.severity() == AlertSeverity.CRITICAL)
                            .count(),
                    (int) visible.stream()
                            .filter(rule -> rule.severity() == AlertSeverity.WARNING)
                            .count(),
                    (int) visible.stream()
                            .filter(rule -> rule.severity() == AlertSeverity.INFO)
                            .count());
        }
    }

    private static final class Deliveries implements AlertDeliveryStore {

        private final List<AlertDelivery> rows = new ArrayList<>();

        @Override
        public void create(AlertDelivery delivery) {
            rows.add(delivery);
        }

        @Override
        public List<AlertDelivery> due(TenantId tenant, Instant now, int limit) {
            return List.of();
        }

        @Override
        public Optional<AlertDelivery> find(TenantId tenant, UUID id) {
            return Optional.empty();
        }

        @Override
        public void update(AlertDelivery delivery) {}

        @Override
        public PageResult<AlertDelivery> page(TenantId tenant, PageRequest request) {
            return PageResult.of(List.copyOf(rows), rows.size(), request);
        }

        @Override
        public Summary summary(TenantId tenant) {
            List<AlertDelivery> visible =
                    rows.stream().filter(row -> row.tenant().equals(tenant)).toList();
            return new Summary(
                    visible.size(),
                    (int) visible.stream()
                            .filter(row -> row.status() == AlertDeliveryStatus.PENDING)
                            .count(),
                    (int) visible.stream()
                            .filter(row -> row.status() == AlertDeliveryStatus.SENT)
                            .count(),
                    (int) visible.stream()
                            .filter(row -> row.status() == AlertDeliveryStatus.DEAD)
                            .count());
        }
    }

    private final class States implements AlertStateStore {

        private final Map<String, AlertState> rows = new LinkedHashMap<>();

        AlertState find(AlertRule rule, String target) {
            return rows.get(rule.id() + "/" + target);
        }

        @Override
        public List<AlertState> list(TenantId tenant, UUID ruleId) {
            return rows.values().stream()
                    .filter(state -> state.ruleId().equals(ruleId))
                    .toList();
        }

        @Override
        public void upsert(AlertState state) {
            rows.put(state.ruleId() + "/" + state.targetKey(), state);
        }

        @Override
        public void delete(TenantId tenant, UUID ruleId, String targetKey) {
            rows.remove(ruleId + "/" + targetKey);
        }

        @Override
        public void append(AlertEvent event) {
            events.add(event);
        }

        @Override
        public Optional<Instant> lastFiringEventAt(TenantId tenant, UUID ruleId, String targetKey) {
            return events.stream()
                    .filter(event -> event.ruleId().equals(ruleId)
                            && event.targetKey().equals(targetKey)
                            && event.state() == AlertEventState.FIRING)
                    .map(AlertEvent::evaluatedAt)
                    .max(Instant::compareTo);
        }

        @Override
        public Optional<AlertEvent> findEvent(TenantId tenant, UUID id) {
            return events.stream().filter(event -> event.id().equals(id)).findFirst();
        }

        @Override
        public PageResult<AlertEvent> pageEvents(TenantId tenant, UUID ruleId, PageRequest request) {
            return PageResult.of(List.copyOf(events), events.size(), request);
        }
    }

    private static final class Leases implements AlertLeaseStore {

        private boolean claimable = true;

        @Override
        public List<TenantId> due(Instant now, int limit) {
            return List.of(TENANT);
        }

        @Override
        public boolean claim(TenantId tenant, String owner, Instant now, Instant until) {
            return claimable;
        }

        @Override
        public void finish(TenantId tenant, String owner, Instant now) {}
    }
}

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
package com.lightningpom.pipeline.core.alert;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseBatchStatus;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.BuildRunStatus;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.service.ServiceRuntime;
import com.lightningpom.observability.client.BuildConfig;
import com.lightningpom.observability.core.alert.AlertPredicates;
import com.lightningpom.observability.core.alert.AlertRule;
import com.lightningpom.observability.core.alert.AlertRuleParams;
import com.lightningpom.observability.core.alert.AlertRuleType;
import com.lightningpom.observability.core.alert.AlertSeverity;
import com.lightningpom.observability.core.alert.AlertSnapshot;
import com.lightningpom.protocol.FileDirection;
import com.lightningpom.protocol.ServiceActualState;
import com.lightningpom.protocol.ServiceDesiredState;
import com.lightningpom.protocol.ServiceHealth;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AlertPredicatesTest {

    private static final Instant NOW = Instant.parse("2026-11-16T16:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;

    @Test
    void agentStaleUsesLastSeenAndSkipsRevokedMachines() {
        AlertRule rule = rule(new AlertRuleParams.AgentStale(10), AlertRuleType.AGENT_STALE);
        AgentRecord stale = agent("a1", NOW.minusSeconds(900), null);
        AgentRecord fresh = agent("a2", NOW.minusSeconds(60), null);
        AgentRecord revoked = agent("a3", NOW.minusSeconds(900), NOW.minusSeconds(30));

        var candidates = AlertPredicates.evaluate(
                rule,
                snapshot(List.of(stale, fresh, revoked), List.of(), true, List.of(), List.of(), true, List.of(), true));

        assertEquals(2, candidates.size());
        assertEquals("15", candidate(candidates, stale.id().value().toString()).value());
        assertEquals(
                AlertPredicates.Verdict.TRUE,
                candidate(candidates, stale.id().value().toString()).verdict());
        assertEquals(
                AlertPredicates.Verdict.FALSE,
                candidate(candidates, fresh.id().value().toString()).verdict());
    }

    @Test
    void agentResourceUsesTheLatestSampleAndCallsMissingDataUnknown() {
        AlertRule rule = rule(new AlertRuleParams.AgentResource(80, 85, 90, 4), AlertRuleType.AGENT_RESOURCE);
        AgentRecord hot = agent("hot", NOW, null);
        AgentRecord quiet = agent("quiet", NOW, null);
        AgentRecord silent = agent("silent", NOW, null);
        AlertSnapshot snapshot = new AlertSnapshot(
                TENANT,
                NOW,
                List.of(hot, quiet, silent),
                List.of(),
                true,
                List.of(),
                List.of(),
                true,
                List.of(),
                true,
                List.of(
                        new AlertSnapshot.AgentResource(hot.id().value(), NOW, 95, 0.20, 0.20, 0.5, 10),
                        new AlertSnapshot.AgentResource(quiet.id().value(), NOW, 10, 0.20, 0.20, 0.5, 10)));

        var candidates = AlertPredicates.evaluate(rule, snapshot);

        assertEquals(
                AlertPredicates.Verdict.TRUE,
                candidate(candidates, hot.id().value().toString()).verdict());
        assertEquals(
                AlertPredicates.Verdict.FALSE,
                candidate(candidates, quiet.id().value().toString()).verdict());
        assertEquals(
                AlertPredicates.Verdict.UNKNOWN,
                candidate(candidates, silent.id().value().toString()).verdict());
        assertEquals(
                "cpu>80,mem>85,disk>90,load>4",
                candidate(candidates, hot.id().value().toString()).threshold());
    }

    @Test
    void serviceFailedWatchesTheSteadyStateAndUsesTheServiceIdAsItsTarget() {
        AlertRule rule = rule(new AlertRuleParams.ServiceFailed(), AlertRuleType.SERVICE_FAILED);
        UUID failed = UUID.randomUUID();
        UUID running = UUID.randomUUID();
        AlertSnapshot snapshot = new AlertSnapshot(
                TENANT,
                NOW,
                List.of(),
                List.of(),
                true,
                List.of(),
                List.of(),
                true,
                List.of(),
                true,
                List.of(),
                List.of(runtime(failed, ServiceActualState.FAILED), runtime(running, ServiceActualState.RUNNING)),
                true);

        var candidates = AlertPredicates.evaluate(rule, snapshot);

        assertEquals(2, candidates.size());
        assertEquals(
                AlertPredicates.Verdict.TRUE,
                candidate(candidates, failed.toString()).verdict());
        assertEquals("FAILED", candidate(candidates, failed.toString()).value());
        assertEquals("FAILED", candidate(candidates, failed.toString()).threshold());
        assertEquals(
                AlertPredicates.Verdict.FALSE,
                candidate(candidates, running.toString()).verdict());
    }

    @Test
    void serviceUnhealthyFiresOnlyOnAnExplicitUnhealthyVerdict() {
        AlertRule rule = rule(new AlertRuleParams.ServiceUnhealthy(), AlertRuleType.SERVICE_UNHEALTHY);
        UUID sick = UUID.randomUUID();
        UUID unknown = UUID.randomUUID();
        UUID healthy = UUID.randomUUID();
        AlertSnapshot snapshot = new AlertSnapshot(
                TENANT,
                NOW,
                List.of(),
                List.of(),
                true,
                List.of(),
                List.of(),
                true,
                List.of(),
                true,
                List.of(),
                List.of(
                        runtime(sick, ServiceActualState.RUNNING, ServiceHealth.UNHEALTHY),
                        runtime(unknown, ServiceActualState.RUNNING, ServiceHealth.UNKNOWN),
                        runtime(healthy, ServiceActualState.RUNNING, ServiceHealth.HEALTHY)),
                true);

        var candidates = AlertPredicates.evaluate(rule, snapshot);

        assertEquals(
                AlertPredicates.Verdict.TRUE,
                candidate(candidates, sick.toString()).verdict());
        assertEquals(
                AlertPredicates.Verdict.FALSE,
                candidate(candidates, unknown.toString()).verdict());
        assertEquals(
                AlertPredicates.Verdict.FALSE,
                candidate(candidates, healthy.toString()).verdict());
        assertEquals("UNHEALTHY", candidate(candidates, sick.toString()).threshold());
    }

    @Test
    void incompleteTransferWindowsTurnAnUncertainTargetIntoUnknown() {
        AlertRule rule = rule(new AlertRuleParams.TransferStalled(10), AlertRuleType.TRANSFER_STALLED);
        TransferLedger.Transfer uncertain =
                transfer("t1", TransferLedger.State.IN_FLIGHT, NOW.minusSeconds(300), NOW.minusSeconds(300));
        TransferLedger.Transfer clear =
                transfer("t2", TransferLedger.State.IN_FLIGHT, NOW.minusSeconds(1200), NOW.minusSeconds(1200));

        var incomplete = AlertPredicates.evaluate(
                rule,
                snapshot(
                        List.of(),
                        List.of(recent(uncertain), recent(clear)),
                        false,
                        List.of(),
                        List.of(),
                        true,
                        List.of(),
                        true));
        assertEquals(
                AlertPredicates.Verdict.UNKNOWN, candidate(incomplete, "t1").verdict());
        assertEquals(AlertPredicates.Verdict.TRUE, candidate(incomplete, "t2").verdict());

        var complete = AlertPredicates.evaluate(
                rule,
                snapshot(
                        List.of(),
                        List.of(recent(uncertain), recent(clear)),
                        true,
                        List.of(),
                        List.of(),
                        true,
                        List.of(),
                        true));
        assertEquals(AlertPredicates.Verdict.FALSE, candidate(complete, "t1").verdict());
    }

    @Test
    void buildFailedCountsOnlyRunsInsideTheWindowAndIsUnknownWhenTruncated() {
        UUID configId = UUID.randomUUID();
        AlertRule rule = rule(new AlertRuleParams.BuildFailed(60, 1), AlertRuleType.BUILD_FAILED);
        BuildRun inWindow = run(configId, BuildRunStatus.FAILED, NOW.minusSeconds(300));
        BuildRun old = run(configId, BuildRunStatus.FAILED, NOW.minusSeconds(7200));
        BuildConfig config = config(configId);

        var complete = AlertPredicates.evaluate(
                rule,
                snapshot(List.of(), List.of(), true, List.of(config), List.of(inWindow, old), true, List.of(), true));
        assertEquals(
                AlertPredicates.Verdict.FALSE,
                candidate(complete, configId.toString()).verdict());

        var truncated = AlertPredicates.evaluate(
                rule,
                snapshot(List.of(), List.of(), true, List.of(config), List.of(inWindow, old), false, List.of(), true));
        assertEquals(
                AlertPredicates.Verdict.UNKNOWN,
                candidate(truncated, configId.toString()).verdict());
    }

    @Test
    void releaseFailureAndPartialBothFire() {
        AlertRule rule = rule(new AlertRuleParams.ReleaseFailed(60), AlertRuleType.RELEASE_FAILED_OR_PARTIAL);
        UUID batchId = UUID.randomUUID();
        BuildReleaseBatch batch = batch(batchId, BuildReleaseBatchStatus.PARTIAL, NOW.minusSeconds(300));

        var candidates = AlertPredicates.evaluate(
                rule, snapshot(List.of(), List.of(), true, List.of(), List.of(), true, List.of(batch), true));

        assertEquals(1, candidates.size());
        assertEquals(batchId.toString(), candidates.getFirst().targetKey());
        assertEquals(AlertPredicates.Verdict.TRUE, candidates.getFirst().verdict());
        assertTrue(candidates.getFirst().value().equals("PARTIAL"));
    }

    private static AlertPredicates.Candidate candidate(List<AlertPredicates.Candidate> candidates, String key) {
        return candidates.stream()
                .filter(c -> c.targetKey().equals(key))
                .findFirst()
                .orElseThrow();
    }

    private static AlertSnapshot snapshot(
            List<AgentRecord> agents,
            List<TransferLedger.RecentTransfer> transfers,
            boolean transfersComplete,
            List<BuildConfig> configs,
            List<BuildRun> runs,
            boolean runsComplete,
            List<BuildReleaseBatch> releases,
            boolean releasesComplete) {
        return new AlertSnapshot(
                TENANT,
                NOW,
                agents,
                transfers,
                transfersComplete,
                configs,
                runs,
                runsComplete,
                releases,
                releasesComplete);
    }

    private static AlertRule rule(AlertRuleParams params, AlertRuleType type) {
        return new AlertRule(
                UUID.randomUUID(),
                TENANT,
                "rule",
                type,
                AlertSeverity.WARNING,
                true,
                params,
                60,
                2,
                true,
                null,
                List.of(UUID.randomUUID()),
                List.of(UUID.randomUUID()),
                "operator",
                NOW,
                "operator",
                NOW);
    }

    private static ServiceRuntime runtime(UUID serviceId, ServiceActualState actual) {
        return runtime(serviceId, actual, ServiceHealth.UNKNOWN);
    }

    private static ServiceRuntime runtime(UUID serviceId, ServiceActualState actual, ServiceHealth health) {
        return new ServiceRuntime(
                TENANT,
                serviceId,
                UUID.randomUUID(),
                ServiceDesiredState.RUNNING,
                actual,
                1L,
                actual == ServiceActualState.FAILED ? 1 : null,
                0,
                List.of(),
                null,
                NOW,
                1,
                health,
                null);
    }

    private static AgentRecord agent(String id, Instant lastSeen, Instant revokedAt) {
        return new AgentRecord(
                new AgentId(UUID.nameUUIDFromBytes(id.getBytes())),
                TENANT,
                id,
                "key-" + id,
                "1.0",
                NOW.minusSeconds(3600),
                lastSeen,
                revokedAt,
                SubjectKind.AGENT);
    }

    private static TransferLedger.Transfer transfer(
            String id, TransferLedger.State state, Instant updated, Instant progress) {
        return new TransferLedger.Transfer(
                id,
                TENANT,
                new AgentId(UUID.nameUUIDFromBytes(("agent-" + id).getBytes())),
                FileDirection.PUSH,
                "digest",
                10,
                "sha",
                state,
                0,
                "",
                NOW.minusSeconds(3600),
                updated,
                progress);
    }

    private static TransferLedger.RecentTransfer recent(TransferLedger.Transfer transfer) {
        return new TransferLedger.RecentTransfer(transfer, false);
    }

    private static BuildConfig config(UUID id) {
        return new BuildConfig(id);
    }

    private static BuildRun run(UUID configId, BuildRunStatus status, Instant requestedAt) {
        return new BuildRun(
                UUID.randomUUID(),
                TENANT,
                configId,
                1,
                status,
                new AgentId(UUID.randomUUID()),
                "operator",
                requestedAt,
                requestedAt,
                requestedAt.plusSeconds(60),
                0,
                null,
                false,
                null);
    }

    private static BuildReleaseBatch batch(UUID id, BuildReleaseBatchStatus status, Instant requestedAt) {
        return new BuildReleaseBatch(
                id,
                TENANT,
                UUID.randomUUID(),
                UUID.randomUUID(),
                status,
                2,
                1,
                1,
                null,
                null,
                "operator",
                requestedAt,
                requestedAt.plusSeconds(60),
                1,
                1024,
                null,
                null);
    }
}

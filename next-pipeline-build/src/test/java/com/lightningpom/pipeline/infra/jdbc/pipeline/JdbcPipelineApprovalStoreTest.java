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
package com.lightningpom.pipeline.infra.jdbc.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.pipeline.core.pipeline.PipelineApproval;
import com.lightningpom.pipeline.core.pipeline.PipelineApprovalStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineApprovalVote;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineJson;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageConfig;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.usecase.DecidePipelineApprovalUseCase;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.lightningpom.platform.infra.jdbc.tx.SpringUnitOfWork;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

/** SQLite proof of approval pause, decision and timeout transitions. */
class JdbcPipelineApprovalStoreTest {

    private static final TenantId TENANT = new TenantId(UUID.randomUUID());
    private static final Instant NOW = Instant.parse("2026-11-26T10:00:00Z");

    @Test
    void approvalPausesThenApprovesResumesAndRejectsFails(@TempDir Path dir) {
        try (Fixture fixture = new Fixture(dir.resolve("approvals.db"))) {
            UUID approver = UUID.randomUUID();
            Pending approved = fixture.pause(approver, NOW.plusSeconds(60));
            Principal caller = new Principal(approver.toString(), TENANT, Set.of(Role.OWNER));
            PipelineApproval decision = fixture.decisions.decide(
                    caller, TENANT, approved.run.id(), approved.stage.id(), true, "looks good", NOW);
            assertEquals(PipelineApprovalStatus.APPROVED, decision.status());
            assertEquals(
                    PipelineRunStatus.RUNNING,
                    fixture.store
                            .findRun(TENANT.value(), approved.run.id())
                            .orElseThrow()
                            .status());
            assertEquals(
                    PipelineStageStatus.SUCCEEDED,
                    fixture.store
                            .findStage(TENANT.value(), approved.stage.id())
                            .orElseThrow()
                            .status());

            Pending rejected = fixture.pause(approver, NOW.plusSeconds(60));
            fixture.decisions.decide(caller, TENANT, rejected.run.id(), rejected.stage.id(), false, "no", NOW);
            assertEquals(
                    PipelineRunStatus.FAILED,
                    fixture.store
                            .findRun(TENANT.value(), rejected.run.id())
                            .orElseThrow()
                            .status());
            assertEquals(
                    "APPROVAL_REJECTED",
                    fixture.store
                            .findStage(TENANT.value(), rejected.stage.id())
                            .orElseThrow()
                            .errorCode());
        }
    }

    @Test
    void anExpiredApprovalIsTimedOutByTheReconcilerPath(@TempDir Path dir) {
        try (Fixture fixture = new Fixture(dir.resolve("approval-timeout.db"))) {
            Pending pending = fixture.pause(UUID.randomUUID(), NOW.minusSeconds(1));
            assertTrue(fixture.approvals.due(NOW, 10).stream()
                    .anyMatch(approval -> approval.stageRunId().equals(pending.stage.id())));
            PipelineApproval expired = fixture.decisions.expire(TENANT, pending.stage.id(), NOW);
            assertEquals(PipelineApprovalStatus.TIMED_OUT, expired.status());
            assertEquals(
                    PipelineRunStatus.FAILED,
                    fixture.store
                            .findRun(TENANT.value(), pending.run.id())
                            .orElseThrow()
                            .status());
            assertEquals(
                    "APPROVAL_TIMEOUT",
                    fixture.store
                            .findStage(TENANT.value(), pending.stage.id())
                            .orElseThrow()
                            .errorCode());
        }
    }

    @Test
    void aStaleTokenCannotDecideAnApproval(@TempDir Path dir) {
        try (Fixture fixture = new Fixture(dir.resolve("approval-token.db"))) {
            Pending pending = fixture.pause(UUID.randomUUID(), NOW.plusSeconds(60));
            assertFalse(fixture.approvals.decide(
                    TENANT.value(),
                    pending.stage.id(),
                    PipelineApprovalStatus.PENDING,
                    PipelineApprovalStatus.APPROVED,
                    "owner",
                    null,
                    NOW,
                    pending.run.fencingToken() + 1));
            assertEquals(
                    PipelineApprovalStatus.PENDING,
                    fixture.approvals
                            .find(TENANT.value(), pending.stage.id())
                            .orElseThrow()
                            .status());
            assertFalse(fixture.approvals.decide(
                    TENANT.value(),
                    pending.stage.id(),
                    PipelineApprovalStatus.PENDING,
                    PipelineApprovalStatus.APPROVED,
                    "owner",
                    null,
                    NOW.plusSeconds(61),
                    pending.run.fencingToken()));
            assertFalse(fixture.approvals.decide(
                    TENANT.value(),
                    pending.stage.id(),
                    PipelineApprovalStatus.PENDING,
                    PipelineApprovalStatus.TIMED_OUT,
                    "system:pipeline-approval",
                    null,
                    NOW,
                    pending.run.fencingToken()));
        }
    }

    @Test
    void eachApproverCanVoteOnlyOnce(@TempDir Path dir) {
        try (Fixture fixture = new Fixture(dir.resolve("approval-votes.db"))) {
            UUID approver = UUID.randomUUID();
            Pending pending = fixture.pause(approver, NOW.plusSeconds(60));
            PipelineApproval approval =
                    fixture.approvals.find(TENANT.value(), pending.stage.id()).orElseThrow();
            PipelineApprovalVote vote = new PipelineApprovalVote(
                    TENANT.value(), approval.id(), approver, PipelineApprovalVote.Decision.APPROVE, "ok", NOW);

            assertTrue(fixture.approvals.castVote(vote));
            assertFalse(fixture.approvals.castVote(vote));
            assertEquals(
                    1, fixture.approvals.votes(TENANT.value(), approval.id()).size());
            assertEquals(
                    vote,
                    fixture.approvals
                            .findVote(TENANT.value(), approval.id(), approver)
                            .orElseThrow());
        }
    }

    private record Pending(PipelineRun run, PipelineStageRun stage) {}

    private static final class Fixture implements AutoCloseable {
        private final HikariDataSource dataSource;
        private final JdbcPipelineStore store;
        private final JdbcPipelineApprovalStore approvals;
        private final DecidePipelineApprovalUseCase decisions;

        private Fixture(Path database) {
            HikariConfig config = new HikariConfig();
            config.setJdbcUrl("jdbc:sqlite:" + database);
            config.setMaximumPoolSize(4);
            dataSource = new HikariDataSource(config);
            new FlywayMigrator(dataSource);
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            DataSourceTransactionManager transactions = new DataSourceTransactionManager(dataSource);
            SpringUnitOfWork unitOfWork = new SpringUnitOfWork(transactions);
            store = new JdbcPipelineStore(jdbc, DatabaseVendor.SQLITE, transactions);
            approvals = new JdbcPipelineApprovalStore(jdbc);
            AuditRecorder audit = (AuditRecorder) Proxy.newProxyInstance(
                    AuditRecorder.class.getClassLoader(),
                    new Class<?>[] {AuditRecorder.class},
                    (proxy, method, args) -> null);
            decisions = new DecidePipelineApprovalUseCase(
                    approvals, store, store, audit, unitOfWork, Duration.ofSeconds(90));
        }

        private Pending pause(UUID approver, Instant deadline) {
            PipelineDefinition definition = new PipelineDefinition(
                    UUID.randomUUID(),
                    TENANT.value(),
                    "approval-" + UUID.randomUUID(),
                    "",
                    true,
                    1,
                    1,
                    "owner",
                    NOW,
                    "owner",
                    NOW,
                    null,
                    List.of());
            store.createDefinition(definition);
            PipelineRun run = store.createRun(
                            definition,
                            new PipelineRun(
                                    UUID.randomUUID(),
                                    TENANT.value(),
                                    definition.id(),
                                    1,
                                    PipelineJson.writeSnapshot(PipelineDefinitionSnapshot.of(definition)),
                                    1,
                                    PipelineRunStatus.QUEUED,
                                    PipelineTriggerSource.MANUAL,
                                    "owner",
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    NOW.plusSeconds(60),
                                    null,
                                    0,
                                    NOW,
                                    NOW))
                    .run();
            assertTrue(store.claimRun(TENANT.value(), run.id(), 0, "instance", NOW.plusSeconds(90), NOW));
            run = store.findRun(TENANT.value(), run.id()).orElseThrow();
            PipelineStageConfig config = PipelineStageConfig.approval(List.of(approver), 60, "FAIL");
            PipelineStageRun stage = new PipelineStageRun(
                    UUID.randomUUID(),
                    TENANT.value(),
                    run.id(),
                    null,
                    "approval",
                    1,
                    "",
                    null,
                    null,
                    PipelineStageStatus.QUEUED,
                    1,
                    PipelineJson.writeConfig(config),
                    "{}",
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    1,
                    0,
                    0,
                    false,
                    0,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    NOW,
                    NOW);
            store.createStage(stage, run.fencingToken());
            assertTrue(store.startStage(TENANT.value(), stage.id(), run.fencingToken(), NOW, deadline));
            PipelineApproval approval = new PipelineApproval(
                    UUID.randomUUID(),
                    TENANT.value(),
                    stage.id(),
                    PipelineApprovalStatus.PENDING,
                    NOW,
                    deadline,
                    List.of(approver),
                    null,
                    null,
                    null);
            approvals.create(approval, run.fencingToken());
            assertTrue(store.pauseForApproval(
                    TENANT.value(), run.id(), stage.id(), run.fencingToken(), deadline, deadline.plusSeconds(30), NOW));
            return new Pending(run, stage);
        }

        @Override
        public void close() {
            dataSource.close();
        }
    }
}

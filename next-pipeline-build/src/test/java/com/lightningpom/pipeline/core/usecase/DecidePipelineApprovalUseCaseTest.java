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
package com.lightningpom.pipeline.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.pipeline.PipelineApprovalPolicy;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineJoin;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.pipeline.core.pipeline.ApprovalDeniedException;
import com.lightningpom.pipeline.core.pipeline.ApprovalNotPendingException;
import com.lightningpom.pipeline.core.pipeline.PipelineApproval;
import com.lightningpom.pipeline.core.pipeline.PipelineApprovalStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineApprovalStore;
import com.lightningpom.pipeline.core.pipeline.PipelineApprovalVote;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunIf;
import com.lightningpom.pipeline.core.pipeline.PipelineStageConfig;
import com.lightningpom.pipeline.core.pipeline.PipelineStageOrchestration;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.pipeline.core.pipeline.StageRefInvalidException;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class DecidePipelineApprovalUseCaseTest {

    private static final TenantId TENANT = new TenantId(UUID.randomUUID());
    private static final Instant NOW = Instant.parse("2026-11-26T10:00:00Z");
    private static final UUID APPROVER = UUID.randomUUID();
    private static final Principal CALLER = new Principal(APPROVER.toString(), TENANT, Set.of(Role.OWNER));
    private static final Principal OTHER = new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OWNER));
    private static final Principal OBSERVER =
            new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OBSERVER));

    @Test
    void approvalResumesTheRunRejectionFailsItAndExpiryRecordsTheTimeout() {
        Fixture approved = new Fixture(NOW.plusSeconds(60));
        PipelineApproval decision = approved.useCase.decide(
                CALLER, TENANT, approved.run.id(), approved.stage.id(), true, "looks good", NOW);
        assertEquals(PipelineApprovalStatus.APPROVED, decision.status());
        assertEquals(PipelineStageStatus.SUCCEEDED, approved.stageStatus);
        assertEquals(PipelineRunStatus.RUNNING, approved.runStatus);
        assertEquals(List.of("pipeline.approve"), approved.actions);

        Fixture rejected = new Fixture(NOW.plusSeconds(60));
        decision = rejected.useCase.decide(CALLER, TENANT, rejected.run.id(), rejected.stage.id(), false, "no", NOW);
        assertEquals(PipelineApprovalStatus.REJECTED, decision.status());
        assertEquals(PipelineStageStatus.FAILED, rejected.stageStatus);
        assertEquals(PipelineRunStatus.FAILED, rejected.runStatus);
        assertEquals("APPROVAL_REJECTED", rejected.reason);

        Fixture expired = new Fixture(NOW.minusSeconds(1));
        decision = expired.useCase.expire(TENANT, expired.stage.id(), NOW);
        assertEquals(PipelineApprovalStatus.TIMED_OUT, decision.status());
        assertEquals("system:pipeline-approval", decision.decidedBy());
        assertEquals(PipelineRunStatus.FAILED, expired.runStatus);
        assertEquals("APPROVAL_TIMEOUT", expired.reason);
    }

    @Test
    void quorumRequiresDistinctVotesAndKeepsLateVotesWithoutChangingTheTerminalDecision() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID late = UUID.randomUUID();
        Fixture fixture = new Fixture(NOW.plusSeconds(60), List.of(first, second, late), 2);
        Principal firstCaller = new Principal(first.toString(), TENANT, Set.of(Role.OWNER));
        Principal secondCaller = new Principal(second.toString(), TENANT, Set.of(Role.OWNER));
        Principal lateCaller = new Principal(late.toString(), TENANT, Set.of(Role.OWNER));

        PipelineApproval pending =
                fixture.useCase.decide(firstCaller, TENANT, fixture.run.id(), fixture.stage.id(), true, "first", NOW);
        assertEquals(PipelineApprovalStatus.PENDING, pending.status());
        assertEquals(PipelineStageStatus.WAITING_APPROVAL, fixture.stage.status());
        assertEquals(1, fixture.votes.size());

        PipelineApproval approved =
                fixture.useCase.decide(secondCaller, TENANT, fixture.run.id(), fixture.stage.id(), true, "second", NOW);
        assertEquals(PipelineApprovalStatus.APPROVED, approved.status());
        assertEquals(PipelineStageStatus.SUCCEEDED, fixture.stageStatus);
        assertEquals(2, fixture.votes.size());

        assertEquals(
                approved,
                fixture.useCase.decide(firstCaller, TENANT, fixture.run.id(), fixture.stage.id(), true, "first", NOW));
        assertThrows(
                ApprovalNotPendingException.class,
                () -> fixture.useCase.decide(
                        firstCaller, TENANT, fixture.run.id(), fixture.stage.id(), false, "changed", NOW));

        PipelineApproval afterLateVote = fixture.useCase.decide(
                lateCaller, TENANT, fixture.run.id(), fixture.stage.id(), false, "late dissent", NOW);
        assertEquals(PipelineApprovalStatus.APPROVED, afterLateVote.status());
        assertEquals(3, fixture.votes.size());
    }

    @Test
    void onlyConfiguredApproversMayDecideBeforeTheDeadlineWithABoundedComment() {
        Fixture fixture = new Fixture(NOW.plusSeconds(60));
        assertThrows(
                ApprovalDeniedException.class,
                () -> fixture.useCase.decide(OTHER, TENANT, fixture.run.id(), fixture.stage.id(), true, null, NOW));
        assertThrows(
                AuthorizationException.class,
                () -> fixture.useCase.decide(OBSERVER, TENANT, fixture.run.id(), fixture.stage.id(), true, null, NOW));
        assertThrows(
                StageRefInvalidException.class,
                () -> fixture.useCase.decide(
                        CALLER, TENANT, fixture.run.id(), fixture.stage.id(), true, "x".repeat(513), NOW));
        assertThrows(
                ApprovalNotPendingException.class,
                () -> fixture.useCase.decide(CALLER, TENANT, UUID.randomUUID(), fixture.stage.id(), true, null, NOW));
        assertThrows(ApprovalNotPendingException.class, () -> fixture.useCase.expire(TENANT, fixture.stage.id(), NOW));

        Fixture overdue = new Fixture(NOW.minusSeconds(1));
        assertThrows(
                ApprovalNotPendingException.class,
                () -> overdue.useCase.decide(CALLER, TENANT, overdue.run.id(), overdue.stage.id(), true, null, NOW));
    }

    @Test
    void staleApprovalStageAndRunTransitionsAreRefused() {
        Fixture alreadyDecided = new Fixture(NOW.plusSeconds(60));
        alreadyDecided.decisionWorks = false;
        assertThrows(
                ApprovalNotPendingException.class,
                () -> alreadyDecided.useCase.decide(
                        CALLER, TENANT, alreadyDecided.run.id(), alreadyDecided.stage.id(), true, null, NOW));

        Fixture stageGone = new Fixture(NOW.plusSeconds(60));
        stageGone.stageWorks = false;
        assertThrows(
                ApprovalNotPendingException.class,
                () -> stageGone.useCase.decide(
                        CALLER, TENANT, stageGone.run.id(), stageGone.stage.id(), true, null, NOW));

        Fixture runGone = new Fixture(NOW.plusSeconds(60));
        runGone.runWorks = false;
        assertThrows(
                ApprovalNotPendingException.class,
                () -> runGone.useCase.decide(CALLER, TENANT, runGone.run.id(), runGone.stage.id(), true, null, NOW));

        Fixture notWaiting = new Fixture(NOW.plusSeconds(60));
        assertThrows(
                ApprovalNotPendingException.class,
                () -> notWaiting.useCase.expire(TENANT, UUID.randomUUID(), NOW.plusSeconds(60)));
    }

    private static final class Fixture {
        private final PipelineRun run;
        private final PipelineStageRun stage;
        private final List<String> actions = new ArrayList<>();
        private final List<PipelineApprovalVote> votes = new ArrayList<>();
        private final AtomicReference<PipelineApproval> approval;
        private final List<UUID> approvers;
        private final int quorum;
        private final DecidePipelineApprovalUseCase useCase;
        private boolean decisionWorks = true;
        private boolean stageWorks = true;
        private boolean runWorks = true;
        private PipelineStageStatus stageStatus;
        private PipelineRunStatus runStatus;
        private String reason;

        private Fixture(Instant deadline) {
            this(deadline, List.of(APPROVER), 1);
        }

        private Fixture(Instant deadline, List<UUID> approvers, int quorum) {
            this.approvers = List.copyOf(approvers);
            this.quorum = quorum;
            UUID runId = UUID.randomUUID();
            UUID stageId = UUID.randomUUID();
            run = new PipelineRun(
                    runId,
                    TENANT.value(),
                    UUID.randomUUID(),
                    1,
                    "{}",
                    1,
                    PipelineRunStatus.PAUSED,
                    PipelineTriggerSource.MANUAL,
                    CALLER.id(),
                    null,
                    null,
                    null,
                    null,
                    NOW,
                    null,
                    null,
                    null,
                    "instance",
                    NOW.plusSeconds(90),
                    NOW,
                    7,
                    NOW,
                    NOW);
            stage = new PipelineStageRun(
                    stageId,
                    TENANT.value(),
                    runId,
                    null,
                    "approval",
                    1,
                    "",
                    null,
                    null,
                    PipelineStageStatus.WAITING_APPROVAL,
                    1,
                    "{}",
                    "{}",
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    0,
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
                    NOW,
                    null,
                    NOW,
                    NOW);
            approval = new AtomicReference<>(new PipelineApproval(
                    UUID.randomUUID(),
                    TENANT.value(),
                    stageId,
                    PipelineApprovalStatus.PENDING,
                    NOW,
                    deadline,
                    approvers,
                    null,
                    null,
                    null));
            PipelineStore runs = proxy(PipelineStore.class, (proxy, method, args) -> switch (method.getName()) {
                case "findStage" -> args[1].equals(stageId) ? Optional.of(stage) : Optional.empty();
                case "findRun" -> args[1].equals(runId) ? Optional.of(run) : Optional.empty();
                case "stageSnapshot" ->
                    new PipelineStageSnapshot(
                            "approval",
                            PipelineStageKind.APPROVAL,
                            0,
                            1,
                            PipelineStageConfig.approval(approvers, 60, "FAIL"),
                            PipelineFailurePolicy.STOP_PIPELINE,
                            PipelineRunIf.ON_SUCCESS,
                            60,
                            true,
                            null,
                            List.of(),
                            new PipelineStageOrchestration(
                                    null,
                                    PipelineJoin.all(),
                                    null,
                                    null,
                                    null,
                                    null,
                                    List.of(),
                                    null,
                                    new PipelineApprovalPolicy(PipelineApprovalPolicy.Scope.PIPELINE, quorum, "FAIL")));
                case "finishStage" -> {
                    stageStatus = (PipelineStageStatus) args[4];
                    reason = (String) args[7];
                    yield stageWorks;
                }
                case "resumeRun" -> {
                    runStatus = PipelineRunStatus.RUNNING;
                    yield runWorks;
                }
                case "finishRun" -> {
                    runStatus = (PipelineRunStatus) args[3];
                    reason = (String) args[4];
                    yield runWorks;
                }
                default -> throw new UnsupportedOperationException(method.getName());
            });
            PipelineApprovalStore approvals = proxy(PipelineApprovalStore.class, (proxy, method, args) -> {
                if (method.getName().equals("find")) {
                    return Optional.of(approval.get());
                }
                if (method.getName().equals("decide")) {
                    if (decisionWorks) {
                        approval.set(new PipelineApproval(
                                approval.get().id(),
                                TENANT.value(),
                                stageId,
                                (PipelineApprovalStatus) args[3],
                                NOW,
                                deadline,
                                approvers,
                                (Instant) args[6],
                                (String) args[4],
                                (String) args[5]));
                    }
                    return decisionWorks;
                }
                if (method.getName().equals("findVote")) {
                    return votes.stream()
                            .filter(vote -> vote.approvalId().equals(args[1])
                                    && vote.approverId().equals(args[2]))
                            .findFirst();
                }
                if (method.getName().equals("castVote")) {
                    PipelineApprovalVote vote = (PipelineApprovalVote) args[0];
                    if (votes.stream()
                            .anyMatch(existing -> existing.approverId().equals(vote.approverId()))) {
                        return false;
                    }
                    votes.add(vote);
                    return true;
                }
                if (method.getName().equals("votes")) {
                    return List.copyOf(votes);
                }
                throw new UnsupportedOperationException(method.getName());
            });
            AuditRecorder audit = proxy(AuditRecorder.class, (proxy, method, args) -> {
                if (method.getName().equals("append")) {
                    actions.add(((AuditEvent) args[0]).action());
                }
                return null;
            });
            useCase = new DecidePipelineApprovalUseCase(
                    approvals, runs, runs, audit, NoTransactionUnitOfWork.INSTANCE, Duration.ofSeconds(90));
        }
    }

    private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }
}

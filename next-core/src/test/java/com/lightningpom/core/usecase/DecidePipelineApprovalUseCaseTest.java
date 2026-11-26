package com.lightningpom.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.pipeline.ApprovalDeniedException;
import com.lightningpom.core.pipeline.ApprovalNotPendingException;
import com.lightningpom.core.pipeline.PipelineApproval;
import com.lightningpom.core.pipeline.PipelineApprovalStatus;
import com.lightningpom.core.pipeline.PipelineApprovalStore;
import com.lightningpom.core.pipeline.PipelineRun;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStageRun;
import com.lightningpom.core.pipeline.PipelineStageStatus;
import com.lightningpom.core.pipeline.PipelineStore;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.core.pipeline.StageRefInvalidException;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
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
        private final AtomicReference<PipelineApproval> approval;
        private final DecidePipelineApprovalUseCase useCase;
        private boolean decisionWorks = true;
        private boolean stageWorks = true;
        private boolean runWorks = true;
        private PipelineStageStatus stageStatus;
        private PipelineRunStatus runStatus;
        private String reason;

        private Fixture(Instant deadline) {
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
                    List.of(APPROVER),
                    null,
                    null,
                    null));
            PipelineStore runs = proxy(PipelineStore.class, (proxy, method, args) -> switch (method.getName()) {
                case "findStage" -> args[1].equals(stageId) ? Optional.of(stage) : Optional.empty();
                case "findRun" -> args[1].equals(runId) ? Optional.of(run) : Optional.empty();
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
                                List.of(APPROVER),
                                (Instant) args[6],
                                (String) args[4],
                                (String) args[5]));
                    }
                    return decisionWorks;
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
                    approvals, runs, audit, NoTransactionUnitOfWork.INSTANCE, Duration.ofSeconds(90));
        }
    }

    private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }
}

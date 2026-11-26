package com.lightningpom.controlplane.application;

import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.BuildRunStatus;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.usecase.CancelBuildRunUseCase;
import java.time.Clock;
import java.time.Instant;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Closes cancellation requests the runner did not acknowledge; never guesses that a process stopped. */
@Component
public class BuildCancelReconciler {

    private final BuildRunStore runs;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final Clock clock;

    public BuildCancelReconciler(BuildRunStore runs, AuditRecorder audit, UnitOfWork unitOfWork, Clock clock) {
        this.runs = runs;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${lightningpom.pipeline.cancel-reconcile-interval:1s}")
    public void reconcile() {
        Instant now = clock.instant();
        for (BuildRun run : runs.cancellationsDue(now)) {
            if (!runs.finish(
                    run.tenant(), run.id(), BuildRunStatus.FAILED, null, BuildRun.CANCEL_TIMEOUT, null, false, now)) {
                continue;
            }
            UnitOfWork work = unitOfWork;
            work.run(() -> audit.append(AuditEvent.of(
                    run.tenant(),
                    run.requestedBy(),
                    CancelBuildRunUseCase.VERB,
                    AuditTargets.RUN + run.id(),
                    AuditDetails.of("runId", run.id().toString(), "outcome", "CANCEL_TIMEOUT"),
                    now)));
        }
    }
}

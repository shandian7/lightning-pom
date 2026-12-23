package com.lightningpom.pipeline.controlplane.application;

import com.lightningpom.core.build.BuildReleaseStatus;
import com.lightningpom.core.build.BuildReleaseStepKind;
import com.lightningpom.core.build.BuildReleaseStepStatus;
import com.lightningpom.pipeline.core.build.BuildRelease;
import com.lightningpom.pipeline.core.usecase.FinishBuildReleaseUseCase;
import java.time.Clock;

/**
 * One target's delivery state within a release fan-out: the row it answers for, the artifacts it has taken,
 * and the terminal it has reached (or not). The terminal compare-and-set lives in the finish use case; this
 * only remembers which terminal won so a later step does not try to end the same row twice.
 */
final class TargetRun {

    private final FinishBuildReleaseUseCase finish;
    final BuildRelease row;
    private final StepLog log;
    private final Clock clock;
    int deliveredCount;
    long deliveredBytes;
    boolean finished;
    boolean cancelled;
    String failureCode;

    TargetRun(FinishBuildReleaseUseCase finish, BuildRelease row, StepLog log, Clock clock) {
        this.finish = finish;
        this.row = row;
        this.log = log;
        this.clock = clock;
    }

    BuildRelease row() {
        return row;
    }

    void succeed() {
        if (finished) {
            return;
        }
        finished = true;
        boolean ended = finish.finishTarget(
                row.tenant(),
                row.id(),
                BuildReleaseStatus.SUCCEEDED,
                deliveredCount,
                deliveredBytes,
                null,
                null,
                clock.instant());
        if (ended) {
            log.target(
                    row,
                    BuildReleaseStepKind.FINISH,
                    BuildReleaseStepStatus.SUCCEEDED,
                    "delivered " + deliveredCount + " artifacts, " + deliveredBytes + " bytes");
        }
    }

    void cancel() {
        if (finished) {
            return;
        }
        finished = true;
        boolean ended = finish.finishTarget(
                row.tenant(),
                row.id(),
                BuildReleaseStatus.CANCELLED,
                deliveredCount,
                deliveredBytes,
                null,
                null,
                clock.instant());
        cancelled = ended;
    }

    void fail(String code, String detail) {
        if (finished) {
            return;
        }
        finished = true;
        failureCode = code;
        boolean ended = finish.finishTarget(
                row.tenant(),
                row.id(),
                BuildReleaseStatus.FAILED,
                deliveredCount,
                deliveredBytes,
                code,
                detail,
                clock.instant());
        if (ended) {
            log.target(row, BuildReleaseStepKind.FINISH, BuildReleaseStepStatus.FAILED, code + ": " + detail);
        }
    }
}

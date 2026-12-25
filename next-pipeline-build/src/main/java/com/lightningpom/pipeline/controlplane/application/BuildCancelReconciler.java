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
package com.lightningpom.pipeline.controlplane.application;

import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.BuildRunStatus;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.pipeline.core.usecase.CancelBuildRunUseCase;
import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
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
    private final ControlPlaneMetrics metrics;

    public BuildCancelReconciler(
            BuildRunStore runs, AuditRecorder audit, UnitOfWork unitOfWork, Clock clock, ControlPlaneMetrics metrics) {
        this.runs = runs;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.clock = clock;
        this.metrics = metrics;
    }

    @Scheduled(fixedDelayString = "${lightningpom.pipeline.cancel-reconcile-interval:1s}")
    public void reconcile() {
        PermissionContext.legacyEntry("scheduler.buildCancelReconciler.reconcile", this::reconcileBody);
    }

    private void reconcileBody() {
        Instant now = clock.instant();
        for (BuildRun run : runs.cancellationsDue(now)) {
            // One run whose row or audit write fails must not end this pass for every run after it: those
            // runs stay CANCELLING and are due again on the next tick. The failure is metered here because
            // swallowing it would otherwise hide it from the shared scheduler error handler.
            try {
                if (!runs.finish(
                        run.tenant(),
                        run.id(),
                        BuildRunStatus.FAILED,
                        null,
                        BuildRun.CANCEL_TIMEOUT,
                        null,
                        false,
                        now)) {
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
            } catch (RuntimeException failure) {
                metrics.schedulerFailed(failure.getClass().getSimpleName());
            }
        }
    }
}

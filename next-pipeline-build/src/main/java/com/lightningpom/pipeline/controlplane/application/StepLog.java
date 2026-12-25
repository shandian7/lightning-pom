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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseStepKind;
import com.lightningpom.core.build.BuildReleaseStepStatus;
import com.lightningpom.pipeline.core.build.BuildRelease;
import com.lightningpom.pipeline.core.build.BuildReleaseStep;
import com.lightningpom.pipeline.core.build.BuildReleaseStepStore;
import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The bounded writer behind every step row of a release batch.
 *
 * <p>{@link BuildReleaseStep#MAX_STEPS_PER_BATCH} is arithmetic over the request's own limits, not a budget an
 * operator sets; the counter is a last line of defence so a future step added without redoing that arithmetic
 * truncates the log instead of growing it without bound.
 *
 * <p>A step write never changes the release's outcome: the machines already ran, and a missing line is a
 * smaller loss than a delivery marked failed because its log was not written.
 */
final class StepLog {

    private static final System.Logger LOG = System.getLogger(StepLog.class.getName());

    private final BuildReleaseStepStore steps;
    private final TenantId tenant;
    private final UUID batchId;
    private final Clock clock;
    private final AtomicInteger written = new AtomicInteger();
    private final AtomicBoolean overflowReported = new AtomicBoolean();

    StepLog(BuildReleaseStepStore steps, BuildReleaseBatch batch, Clock clock) {
        this.steps = steps;
        this.tenant = batch.tenant();
        this.batchId = batch.id();
        this.clock = clock;
    }

    void shared(BuildReleaseStepKind kind, BuildReleaseStepStatus status, String detail) {
        append(null, kind, status, detail);
    }

    void target(BuildRelease target, BuildReleaseStepKind kind, BuildReleaseStepStatus status, String detail) {
        append(target.id(), kind, status, detail);
    }

    private void append(UUID targetId, BuildReleaseStepKind kind, BuildReleaseStepStatus status, String detail) {
        if (written.incrementAndGet() > BuildReleaseStep.MAX_STEPS_PER_BATCH) {
            if (overflowReported.compareAndSet(false, true)) {
                LOG.log(
                        System.Logger.Level.WARNING,
                        "build release " + batchId + " reached the step ceiling of "
                                + BuildReleaseStep.MAX_STEPS_PER_BATCH + "; later steps are not recorded");
            }
            return;
        }
        try {
            steps.append(tenant, batchId, targetId, kind, status, stepDetail(detail), clock.instant());
        } catch (RuntimeException notRecorded) {
            LOG.log(
                    System.Logger.Level.WARNING,
                    "build release " + batchId + " step " + kind + " was not recorded",
                    notRecorded);
        }
    }

    /** A one-line detail inside the step column; control characters would break the line's shape. */
    static String stepDetail(String detail) {
        if (detail == null) {
            return null;
        }
        String cleaned = detail.replaceAll("\\p{Cntrl}", " ");
        return cleaned.length() <= BuildReleaseStep.MAX_DETAIL_CHARS
                ? cleaned
                : cleaned.substring(0, BuildReleaseStep.MAX_DETAIL_CHARS);
    }
}

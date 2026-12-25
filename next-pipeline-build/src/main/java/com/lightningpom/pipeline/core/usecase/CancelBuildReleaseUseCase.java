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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.build.BuildConfigNotFoundException;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.build.BuildReleaseRefusedException;
import com.lightningpom.pipeline.core.build.BuildReleaseSnapshot;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import java.time.Instant;
import java.util.UUID;

/**
 * Files an operator's request to stop a release that is still running.
 *
 * <p>This use case does not touch a machine. It flips one flag on the batch and writes one audit event;
 * the driver reads the flag at each step boundary and is the only thing that ends target rows. That split
 * is the whole shape: a REST request can never claim a transfer stopped when the artifact is mid-flight,
 * and a cancel that arrived after the batch finished cannot rewrite its terminal.
 *
 * <p>The flag write is a compare-and-set on the running status, so only the first cancel for one batch
 * reaches the chain. Details carry counts only - never a path, a root id or an agent name - because the
 * chain records who asked for a stop, not the layout of a customer's machine.
 *
 * <p>Authorization is {@link Action#MANAGE_BUILDS}, the same as starting a release: an operator who may
 * ship an artifact may also stop the fan-out they started. There is no confirm echo on this route (unlike
 * rollback): the cancel stops work, it does not rewrite files, and the audit names the batch it stopped.
 */
public final class CancelBuildReleaseUseCase {

    public static final Action ACTION = Action.MANAGE_BUILDS;

    public static final String VERB = "build.release.cancel";

    private static final System.Logger LOG = System.getLogger(CancelBuildReleaseUseCase.class.getName());

    private final BuildReleaseStore releases;
    private final BuildConfigStore configs;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public CancelBuildReleaseUseCase(
            BuildReleaseStore releases, BuildConfigStore configs, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.releases = releases;
        this.configs = configs;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    /**
     * @return the batch and its target rows as they stand when the request is filed; never null
     * @throws BuildReleaseRefusedException when the batch is missing or already terminal
     */
    public BuildReleaseSnapshot cancel(Principal caller, TenantId tenant, UUID batchId, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        BuildReleaseBatch batch = releases.findBatch(tenant, batchId)
                .orElseThrow(() -> new BuildReleaseRefusedException(
                        BuildReleaseRefusedException.Reason.NOT_SUCCEEDED,
                        "no release " + batchId + " in this tenant"));
        // The action grant says the caller may cancel releases; it does not say which configurations. A custom
        // role limited to some configuration ids must not stop a release of a configuration outside its scope,
        // so the same BUILD_CONFIG row check rollback and the build-run cancellation make applies here too.
        BuildConfig config = configs.find(tenant, batch.configId())
                .orElseThrow(() -> new BuildConfigNotFoundException(
                        "no build configuration " + batch.configId() + " in this tenant"));
        RoleBasedAuthorizer.requireRow(
                caller, ACTION, ResourceType.BUILD_CONFIG, tenant, config.id(), config.createdBy());
        if (batch.status().isTerminal()) {
            throw new BuildReleaseRefusedException(
                    BuildReleaseRefusedException.Reason.ALREADY_FINISHED,
                    "release " + batchId + " is " + batch.status() + " and cannot be cancelled");
        }

        Integer flipped = unitOfWork.run(() -> {
            if (!releases.requestCancel(tenant, batchId, now)) {
                return 0;
            }
            // Counts only: the operator can read the per-target rows for the "where"; the chain keeps the
            // "who". The batch's own counts stay zero until it finishes, so the number of targets this stop
            // can still reach comes from the target rows, which are the progress record while it runs.
            long stopped = releases.targets(tenant, batchId).stream()
                    .filter(target -> !target.status().isTerminal())
                    .count();
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    VERB,
                    AuditTargets.RELEASE + batchId,
                    AuditDetails.of(
                            "count", Integer.toString(batch.targetCount()),
                            "code", Long.toString(stopped)),
                    now));
            return 1;
        });
        if (flipped == null || flipped == 0) {
            // A concurrent cancel or a driver that finished between the read and the write. The flag is the
            // truth; the chain already carries whichever write got there first, so do not append another.
            LOG.log(
                    System.Logger.Level.INFO,
                    "release " + batchId + " cancel did not flip the flag; another writer won the race");
        }
        BuildReleaseBatch current = releases.findBatch(tenant, batchId).orElse(batch);
        return new BuildReleaseSnapshot(current, releases.targets(tenant, batchId));
    }
}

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
import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.pipeline.PipelineGrant;
import com.lightningpom.core.pipeline.PipelineGrantStore;
import com.lightningpom.core.pipeline.PipelineGrantValidator;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.security.Principal;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantRunLink;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantRunLinkStore;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineGrantExpiredException;
import com.lightningpom.pipeline.core.pipeline.PipelineGrantRequiredException;
import com.lightningpom.pipeline.core.pipeline.PipelineJson;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunExecution;
import com.lightningpom.pipeline.core.pipeline.PipelineRunStore;
import com.lightningpom.pipeline.core.pipeline.PipelineStartResult;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** The cross-tenant sub-pipeline half of {@link RunPipelineUseCase}: grants, links and replayed starts. */
final class RunPipelineCrossTenantSupport {

    private final PipelineDefinitionQueries definitions;
    private final PipelineRunStore runs;
    private final PipelineGrantStore grants;
    private final PipelineCrossTenantRunLinkStore crossTenantRuns;

    RunPipelineCrossTenantSupport(
            PipelineDefinitionQueries definitions,
            PipelineRunStore runs,
            PipelineGrantStore grants,
            PipelineCrossTenantRunLinkStore crossTenantRuns) {
        this.definitions = definitions;
        this.runs = runs;
        this.grants = grants;
        this.crossTenantRuns = crossTenantRuns;
    }

    Optional<PipelineStartResult> replayIfExists(
            TenantId tenant,
            PipelineDefinition definition,
            PipelineRunExecution execution,
            String idempotencyKey,
            Instant now,
            RunPipelineUseCase.CrossTenantParent crossTenant,
            RunPipelineStarter.Host host) {
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            PipelineRun existing = runs.findRunByIdempotency(tenant.value(), definition.id(), idempotencyKey)
                    .orElse(null);
            if (existing != null) {
                RunPipelineExecutions.validateReplayParameters(existing, execution);
                if (crossTenant != null) {
                    return Optional.of(host.inTransaction(
                            () -> new PipelineStartResult(ensureCrossTenantLink(existing, crossTenant, now), true)));
                }
                return Optional.of(new PipelineStartResult(existing, true));
            }
        }
        return Optional.empty();
    }

    Optional<PipelineStartResult> replayAfterConflict(
            TenantId tenant,
            PipelineDefinition definition,
            PipelineRunExecution execution,
            String idempotencyKey,
            Instant now,
            RunPipelineUseCase.CrossTenantParent crossTenant,
            RunPipelineStarter.Host host) {
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            PipelineRun replayed = runs.findRunByIdempotency(tenant.value(), definition.id(), idempotencyKey)
                    .orElse(null);
            if (replayed != null) {
                RunPipelineExecutions.validateReplayParameters(replayed, execution);
                if (crossTenant != null) {
                    return Optional.of(host.inTransaction(
                            () -> new PipelineStartResult(ensureCrossTenantLink(replayed, crossTenant, now), true)));
                }
                return Optional.of(new PipelineStartResult(replayed, true));
            }
        }
        return Optional.empty();
    }

    @SuppressWarnings("PMD.ExcessiveParameterList")
    PipelineStartResult rerun(
            Principal caller,
            TenantId tenant,
            UUID originalRunId,
            boolean useCurrentDefinition,
            PipelineDefinitionSnapshot snapshot,
            String snapshotJson,
            String idempotencyKey,
            Instant now,
            RunPipelineExecutions executions,
            RunPipelineStarter.Host host) {
        PipelineRun original = requireRun(tenant, originalRunId);
        if (original.status() != PipelineRunStatus.FAILED
                && original.status() != PipelineRunStatus.CANCELLED
                && original.status() != PipelineRunStatus.PARTIAL
                && original.status() != PipelineRunStatus.ABNORMAL) {
            throw new PipelineConflictException("only a failed, cancelled, partial or abnormal run may be rerun", null);
        }
        PipelineDefinition definition = useCurrentDefinition
                ? requireDefinition(tenant, original.definitionId())
                : definitions
                        .findDefinitionIncludingDeleted(tenant.value(), original.definitionId())
                        .orElseThrow(() -> new PipelineNotFoundException("pipeline definition not found"));
        PipelineDefinitionSnapshot selected = useCurrentDefinition
                ? PipelineDefinitionSnapshot.of(definition, executions.deliveryFailureAffectsRun())
                : snapshot == null
                        ? PipelineDefinitionSnapshot.of(definition, executions.deliveryFailureAffectsRun())
                        : snapshot;
        String selectedJson = useCurrentDefinition
                ? PipelineJson.writeSnapshot(selected)
                : snapshotJson == null ? PipelineJson.writeSnapshot(selected) : snapshotJson;
        return host.startCore(
                caller.id(),
                tenant,
                definition,
                selected,
                selectedJson,
                com.lightningpom.core.pipeline.PipelineTriggerSource.RERUN,
                original.id(),
                selected.options().formatVersion() == 2
                        ? executions.freshExecution(original, selected, now)
                        : executions.executionFor(definition, null, 5, now),
                idempotencyKey,
                now,
                null);
    }

    boolean grantsMissing() {
        return grants == null || crossTenantRuns == null;
    }

    void authorizeCrossTenantCall(
            TenantId childTenant, UUID childDefinitionId, RunPipelineUseCase.CrossTenantParent parent, Instant now) {
        PipelineGrant outbound;
        PipelineGrant inbound;
        if (parent.parentTenantId().compareTo(childTenant.value()) <= 0) {
            outbound = grants.findForUpdate(parent.parentTenantId(), parent.grantId())
                    .orElseThrow(() ->
                            new PipelineGrantRequiredException("cross-tenant sub-pipeline requires a CALL grant"));
            inbound =
                    grants.findForUpdate(childTenant.value(), parent.grantId()).orElse(null);
        } else {
            inbound =
                    grants.findForUpdate(childTenant.value(), parent.grantId()).orElse(null);
            outbound = grants.findForUpdate(parent.parentTenantId(), parent.grantId())
                    .orElseThrow(() ->
                            new PipelineGrantRequiredException("cross-tenant sub-pipeline requires a CALL grant"));
        }
        var blocker = PipelineGrantValidator.callBlocker(
                outbound, inbound, parent.parentTenantId(), parent.parentDefinitionId(), childDefinitionId, now);
        if (blocker.isPresent()) {
            if ("GRANT_EXPIRED".equals(blocker.get())) {
                throw new PipelineGrantExpiredException("pipeline grant has expired");
            }
            throw new PipelineGrantRequiredException("pipeline grant does not cover this sub-pipeline call");
        }
    }

    PipelineRun requireMatchingCrossTenantChild(
            TenantId childTenant, UUID childDefinitionId, PipelineCrossTenantRunLink link) {
        if (!link.childTenantId().equals(childTenant.value())
                || !link.childDefinitionId().equals(childDefinitionId)) {
            throw new PipelineConflictException("cross-tenant run link points to another child definition", null);
        }
        return requireRun(childTenant, link.childRunId());
    }

    PipelineRun ensureCrossTenantLink(PipelineRun child, RunPipelineUseCase.CrossTenantParent parent, Instant now) {
        PipelineCrossTenantRunLink link = crossTenantRuns.link(new PipelineCrossTenantRunLink(
                UUID.randomUUID(),
                parent.parentTenantId(),
                parent.parentRunId(),
                parent.parentStageRunId(),
                parent.parentDefinitionId(),
                child.tenantId(),
                child.id(),
                child.definitionId(),
                parent.grantId(),
                parent.instanceKey(),
                parent.callDepth(),
                parent.mode(),
                PipelineCrossTenantRunLink.State.PENDING,
                0,
                now,
                null,
                null,
                null,
                null,
                now,
                now));
        if (!link.childRunId().equals(child.id())) {
            throw new PipelineConflictException("cross-tenant run link points to another child", null);
        }
        return child;
    }

    PipelineDefinition requireDefinition(TenantId tenant, UUID id) {
        return definitions
                .findDefinition(tenant.value(), id)
                .orElseThrow(() -> new PipelineNotFoundException("pipeline " + id + " not found"));
    }

    PipelineRun requireRun(TenantId tenant, UUID id) {
        return runs.findRun(tenant.value(), id)
                .orElseThrow(() -> new PipelineNotFoundException("pipeline run " + id + " not found"));
    }
}

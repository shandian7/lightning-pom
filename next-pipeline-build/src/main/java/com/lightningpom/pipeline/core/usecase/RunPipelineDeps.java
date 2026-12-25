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

import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineGrantStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.pipeline.core.pipeline.PipelineAdmissionStore;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantRunLinkStore;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineRunStore;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStore;
import com.lightningpom.pipeline.core.pipeline.PipelineValidator;
import java.time.Duration;

/**
 * The collaborators one {@link RunPipelineUseCase} is built from.
 *
 * <p>This replaced six public constructors that grew one boolean or collaborator at a time. The record makes
 * every dependency visible at once, and the factory plus withers keep the common call sites as short as the
 * old convenience constructors were: {@code minimal(...)} for the plain manual trigger, then only the option
 * a caller actually changes. Defaults are applied here, so the use case itself holds no constructor policy.
 */
public record RunPipelineDeps(
        PipelineDefinitionQueries definitions,
        PipelineRunStore runs,
        PipelineStageStore stages,
        PipelineValidator validator,
        AuditRecorder audit,
        UnitOfWork unitOfWork,
        Duration queueLease,
        Duration cancelAckTimeout,
        boolean deliveryFailureAffectsRun,
        PipelineFeatures features,
        PipelineAdmissionStore admission,
        int maxQueueDepth,
        PipelineGrantStore grants,
        PipelineCrossTenantRunLinkStore crossTenantRuns) {

    public RunPipelineDeps {
        queueLease = queueLease == null || queueLease.isNegative() || queueLease.isZero()
                ? Duration.ofSeconds(60)
                : queueLease;
        cancelAckTimeout = cancelAckTimeout == null || cancelAckTimeout.isNegative() || cancelAckTimeout.isZero()
                ? Duration.ofSeconds(60)
                : cancelAckTimeout;
        features = features == null ? PipelineFeatures.disabled() : features;
        maxQueueDepth = maxQueueDepth < 1 ? RunPipelineUseCase.MAX_QUEUE_DEPTH : maxQueueDepth;
    }

    /** The manual trigger's six facts; every option is at its documented default. */
    public static RunPipelineDeps minimal(
            PipelineDefinitionQueries definitions,
            PipelineRunStore runs,
            PipelineStageStore stages,
            PipelineValidator validator,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            Duration queueLease,
            Duration cancelAckTimeout) {
        return new RunPipelineDeps(
                definitions,
                runs,
                stages,
                validator,
                audit,
                unitOfWork,
                queueLease,
                cancelAckTimeout,
                false,
                PipelineFeatures.disabled(),
                null,
                RunPipelineUseCase.MAX_QUEUE_DEPTH,
                null,
                null);
    }

    public RunPipelineDeps withDeliveryFailureAffectsRun(boolean value) {
        return new RunPipelineDeps(
                definitions,
                runs,
                stages,
                validator,
                audit,
                unitOfWork,
                queueLease,
                cancelAckTimeout,
                value,
                features,
                admission,
                maxQueueDepth,
                grants,
                crossTenantRuns);
    }

    public RunPipelineDeps withFeatures(PipelineFeatures value) {
        return new RunPipelineDeps(
                definitions,
                runs,
                stages,
                validator,
                audit,
                unitOfWork,
                queueLease,
                cancelAckTimeout,
                deliveryFailureAffectsRun,
                value,
                admission,
                maxQueueDepth,
                grants,
                crossTenantRuns);
    }

    public RunPipelineDeps withAdmission(PipelineAdmissionStore value, int queueDepth) {
        return new RunPipelineDeps(
                definitions,
                runs,
                stages,
                validator,
                audit,
                unitOfWork,
                queueLease,
                cancelAckTimeout,
                deliveryFailureAffectsRun,
                features,
                value,
                queueDepth,
                grants,
                crossTenantRuns);
    }

    public RunPipelineDeps withCrossTenant(PipelineGrantStore grantStore, PipelineCrossTenantRunLinkStore links) {
        return new RunPipelineDeps(
                definitions,
                runs,
                stages,
                validator,
                audit,
                unitOfWork,
                queueLease,
                cancelAckTimeout,
                deliveryFailureAffectsRun,
                features,
                admission,
                maxQueueDepth,
                grantStore,
                links);
    }
}

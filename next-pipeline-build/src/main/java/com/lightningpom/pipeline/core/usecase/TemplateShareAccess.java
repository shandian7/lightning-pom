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
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineLimitExceededException;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineTemplateBindingInvalidException;
import com.lightningpom.core.pipeline.PipelineTemplateShare;
import com.lightningpom.core.pipeline.PipelineTemplateShareStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Principal;
import com.lightningpom.pipeline.core.pipeline.PipelineJson;
import com.lightningpom.pipeline.core.pipeline.PipelineTemplate;
import com.lightningpom.pipeline.core.pipeline.PipelineTemplateBindingCatalog;
import com.lightningpom.pipeline.core.pipeline.PipelineTemplatePortability;
import com.lightningpom.pipeline.core.pipeline.PipelineTemplatePortability.Binding;
import com.lightningpom.pipeline.core.pipeline.PipelineTemplatePortability.ResourceType;
import com.lightningpom.pipeline.core.pipeline.PipelineTemplatePortable;
import com.lightningpom.pipeline.core.pipeline.PipelineTemplateStore;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Visibility, binding and portability helpers for {@link ManagePipelineTemplateSharesUseCase}. */
final class TemplateShareAccess {

    private final PipelineTemplateShareStore shares;
    private final PipelineTemplateStore templates;
    private final PipelineTemplateBindingCatalog catalog;
    private final PipelineFeatures features;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    TemplateShareAccess(
            PipelineTemplateShareStore shares,
            PipelineTemplateStore templates,
            PipelineTemplateBindingCatalog catalog,
            PipelineFeatures features,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        this.shares = shares;
        this.templates = templates;
        this.catalog = catalog;
        this.features = features;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    PipelineTemplatePortable portable(Principal caller, TenantId tenant, PipelineTemplateShare share, Instant now) {
        PipelineTemplate template = requireTemplate(share.tenantId(), share.templateId());
        unitOfWork.run(() -> {
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    ManagePipelineTemplateSharesUseCase.SHARE,
                    AuditTargets.PIPELINE_TEMPLATE_SHARE + share.id(),
                    AuditDetails.of(
                            "templateId", share.templateId().toString(),
                            "counterpartyTenantId", share.tenantId().toString(),
                            "outcome", "preview"),
                    now));
            audit.append(AuditEvent.of(
                    new TenantId(share.tenantId()),
                    caller.id(),
                    ManagePipelineTemplateSharesUseCase.SHARE,
                    AuditTargets.PIPELINE_TEMPLATE_SHARE + share.id(),
                    AuditDetails.of(
                            "templateId", share.templateId().toString(),
                            "counterpartyTenantId", tenant.value().toString(),
                            "outcome", "preview"),
                    now));
            return null;
        });
        return requireWithinSize(template, PipelineTemplatePortability.portable(template));
    }

    /** A portable body larger than 4 MiB is refused before it is stored or handed to another tenant. */
    static void requireWithinSize(PipelineTemplate template) {
        requireWithinSize(template, null);
    }

    static <T> T requireWithinSize(PipelineTemplate template, T portable) {
        int bytes = PipelineJson.writeStages(template.stages()).getBytes(StandardCharsets.UTF_8).length;
        if (bytes > 4 * 1024 * 1024) {
            throw new PipelineLimitExceededException("portable template exceeds 4 MiB");
        }
        return portable;
    }

    PipelineTemplateShare requireVisibleShare(TenantId tenant, UUID shareId, Instant now) {
        PipelineTemplateShare share = shares.findReceived(tenant.value(), shareId)
                .orElseThrow(() -> new PipelineNotFoundException("pipeline template share not found"));
        if (!share.visibleAt(now)) {
            throw new PipelineTemplateBindingInvalidException("this template share is not active");
        }
        return share;
    }

    PipelineTemplate requireTemplate(UUID tenantId, UUID templateId) {
        return templates
                .find(tenantId, templateId)
                .orElseThrow(() -> new PipelineNotFoundException("pipeline template " + templateId + " not found"));
    }

    void bindAndValidate(TenantId tenant, PipelineTemplate template, List<Binding> bindings) {
        Set<String> required = PipelineTemplatePortability.placeholders(template.stages());
        Map<String, Binding> provided = new LinkedHashMap<>();
        for (Binding binding : bindings == null ? List.<Binding>of() : bindings) {
            if (provided.put(binding.placeholder(), binding) != null) {
                throw new PipelineTemplateBindingInvalidException(
                        "placeholder " + binding.placeholder() + " is bound twice");
            }
        }
        Set<String> missing = new LinkedHashSet<>(required);
        missing.removeAll(provided.keySet());
        Set<String> unknown = new LinkedHashSet<>(provided.keySet());
        unknown.removeAll(required);
        if (!missing.isEmpty() || !unknown.isEmpty()) {
            throw new PipelineTemplateBindingInvalidException(
                    "resource bindings do not cover the template: missing=" + missing + " unknown=" + unknown);
        }
        for (String placeholder : required) {
            Binding binding = provided.get(placeholder);
            ResourceType expected = PipelineTemplatePortability.slots(template.stages()).stream()
                    .filter(slot -> slot.placeholder().equals(placeholder))
                    .map(PipelineTemplatePortability.Slot::resourceType)
                    .findFirst()
                    .orElseThrow();
            if (binding.resourceType() != expected) {
                throw new PipelineTemplateBindingInvalidException(
                        "placeholder " + placeholder + " needs a " + expected + " binding");
            }
            requireTenantResource(tenant, binding);
        }
    }

    void requireTenantResource(TenantId tenant, Binding binding) {
        if (!catalog.exists(tenant, binding.resourceType(), binding.resourceId())) {
            throw new PipelineTemplateBindingInvalidException("binding " + binding.placeholder() + " names a "
                    + binding.resourceType() + " that does not belong to this tenant");
        }
    }

    void requireCrossTenantTemplates() {
        if (!features.crossTenantTemplates()) {
            throw new PipelineTemplateBindingInvalidException("cross-tenant template sharing is disabled");
        }
    }
}

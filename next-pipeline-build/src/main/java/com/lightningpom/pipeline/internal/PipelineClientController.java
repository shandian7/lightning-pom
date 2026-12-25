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
package com.lightningpom.pipeline.internal;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.pipeline.PipelineGrant;
import com.lightningpom.core.pipeline.PipelineTemplateBindingInvalidException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineJson;
import com.lightningpom.pipeline.core.pipeline.PipelineTemplate;
import com.lightningpom.pipeline.core.pipeline.PipelineTemplatePortability;
import com.lightningpom.pipeline.core.pipeline.PipelineTemplateStore;
import com.lightningpom.pipeline.core.usecase.ManagePipelineGrantsUseCase;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The pipeline domain the identity service reaches into.
 *
 * <p>The identity service reaches into the pipeline domain for exactly one reason: a cross-tenant invite
 * names a definition or a template, and redeeming it files a grant. Those are questions the owning service
 * answers - the stages, the portability rules and the serialized size are its own, and asking is both
 * smaller and more honest than re-deriving them here.
 *
 * <p>A row that does not exist is answered with an empty body rather than a refusal: the reading ports
 * answer with an empty optional, and an error would say something the caller did not ask about.
 */
@RestController
@RequestMapping("/internal/pipeline-client")
public class PipelineClientController {

    private final PipelineDefinitionQueries definitions;
    private final PipelineTemplateStore templates;
    private final ManagePipelineGrantsUseCase grants;

    public PipelineClientController(
            PipelineDefinitionQueries definitions,
            PipelineTemplateStore templates,
            ManagePipelineGrantsUseCase grants) {
        this.definitions = definitions;
        this.templates = templates;
        this.grants = grants;
    }

    /** One definition, or nothing when this tenant has no such id. */
    @PostMapping("/find-definition")
    public DefinitionView findDefinition(@RequestBody DefinitionRequest request) {
        UUID tenantId = InternalCaller.tenantId(request.tenantId());
        UUID definitionId = InternalCaller.id(request.definitionId(), "definitionId");
        return definitions
                .findDefinition(tenantId, definitionId)
                .map(DefinitionView::of)
                .orElse(null);
    }

    /** One template, or nothing when this tenant has no such id. */
    @PostMapping("/find-template")
    public TemplateView findTemplate(@RequestBody TemplateRequest request) {
        UUID tenantId = InternalCaller.tenantId(request.tenantId());
        UUID templateId = InternalCaller.id(request.templateId(), "templateId");
        return templates.find(tenantId, templateId).map(TemplateView::of).orElse(null);
    }

    /**
     * Refuses a template that may not cross a tenant boundary.
     *
     * <p>The rules are this service's own: they are about stage shapes the calling service does not read.
     */
    @PostMapping("/require-portable-template")
    public void requirePortableTemplate(@RequestBody TemplateRequest request) {
        PipelineTemplate template = requireTemplate(request);
        try {
            PipelineTemplatePortability.requirePortable(template.stages());
        } catch (PipelineTemplateBindingInvalidException refused) {
            throw new IllegalArgumentException(refused.getMessage());
        }
    }

    /** The serialized size of a template's stages, for the size ceiling a share invite carries. */
    @PostMapping("/portable-template-size-bytes")
    public SizeView portableTemplateSizeBytes(@RequestBody TemplateRequest request) {
        PipelineTemplate template = requireTemplate(request);
        byte[] serialized = PipelineJson.writeStages(template.stages()).getBytes(StandardCharsets.UTF_8);
        return new SizeView(serialized.length);
    }

    /** Mints one half of a grant and answers with the row this service filed. */
    @PostMapping("/create-grant")
    public PipelineGrant createGrant(@RequestBody CreateGrantRequest request) {
        TenantId tenant = InternalCaller.tenant(request.tenantId());
        Principal caller = InternalCaller.principal(request.callerId(), tenant);
        ManagePipelineGrantsUseCase.GrantRequest body = new ManagePipelineGrantsUseCase.GrantRequest(
                request.direction(),
                request.counterpartyTenantId() == null
                        ? null
                        : InternalCaller.id(request.counterpartyTenantId(), "counterpartyTenantId"),
                request.upstreamDefinitionId() == null
                        ? null
                        : InternalCaller.id(request.upstreamDefinitionId(), "upstreamDefinitionId"),
                request.downstreamDefinitionId() == null
                        ? null
                        : InternalCaller.id(request.downstreamDefinitionId(), "downstreamDefinitionId"),
                request.scopes() == null ? Set.of() : Set.copyOf(request.scopes()),
                request.enabled(),
                request.expiresAtEpochMillis());
        Instant now = InternalCaller.instant(request.now());
        return InternalCaller.call(() -> grants.create(caller, tenant, body, now));
    }

    private PipelineTemplate requireTemplate(TemplateRequest request) {
        UUID tenantId = InternalCaller.tenantId(request.tenantId());
        UUID templateId = InternalCaller.id(request.templateId(), "templateId");
        return templates
                .find(tenantId, templateId)
                .orElseThrow(
                        () -> new IllegalArgumentException("no pipeline template " + templateId + " in this tenant"));
    }

    /** One definition, as the reading service needs it: the id, the name and whether it may run. */
    public record DefinitionView(UUID id, String name, boolean enabled) {

        static DefinitionView of(PipelineDefinition definition) {
            return new DefinitionView(definition.id(), definition.name(), definition.enabled());
        }
    }

    /** One template, as the reading service needs it: the id and the name. */
    public record TemplateView(UUID id, String name) {

        static TemplateView of(PipelineTemplate template) {
            return new TemplateView(template.id(), template.name());
        }
    }

    /** The serialized size of a template's stages. */
    public record SizeView(int bytes) {}

    /** The read's request: the tenant and the definition it names. */
    public record DefinitionRequest(String tenantId, String definitionId) {}

    /** The read's request: the tenant and the template it names. */
    public record TemplateRequest(String tenantId, String templateId) {}

    /** The grant's request: who asks, which tenant, and the two definitions the grant joins. */
    public record CreateGrantRequest(
            String callerId,
            String tenantId,
            PipelineGrant.Direction direction,
            String counterpartyTenantId,
            String upstreamDefinitionId,
            String downstreamDefinitionId,
            Set<PipelineGrant.Scope> scopes,
            Boolean enabled,
            Long expiresAtEpochMillis,
            String now) {}
}

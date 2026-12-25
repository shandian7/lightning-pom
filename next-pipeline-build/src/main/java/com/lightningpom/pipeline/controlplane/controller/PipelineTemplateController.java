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
package com.lightningpom.pipeline.controlplane.controller;

import com.lightningpom.core.Uuids;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineTemplate;
import com.lightningpom.pipeline.core.usecase.ManagePipelineTemplatesUseCase;
import java.net.URI;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Tenant-local reusable pipeline templates. */
@RestController
@RequestMapping("/api/v1/pipeline-templates")
@ConditionalOnProperty(name = "lightningpom.pipeline.enabled", havingValue = "true", matchIfMissing = true)
public class PipelineTemplateController {

    private final ManagePipelineTemplatesUseCase templates;
    private final com.lightningpom.pipeline.core.usecase.ManagePipelineTemplateSharesUseCase shares;
    private final Clock clock;

    public PipelineTemplateController(
            ManagePipelineTemplatesUseCase templates,
            com.lightningpom.pipeline.core.usecase.ManagePipelineTemplateSharesUseCase shares,
            Clock clock) {
        this.templates = templates;
        this.shares = shares;
        this.clock = clock;
    }

    @GetMapping
    public PageResult<PipelineTemplateSummaryView> list(
            @AuthenticationPrincipal com.lightningpom.core.security.Principal caller,
            @RequestParam(name = "name", required = false) String name,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        PageRequest page = PageRequest.of(current, size);
        List<PipelineTemplateSummaryView> rows = new ArrayList<>();
        int localPage = 1;
        while (true) {
            PageResult<PipelineTemplate> local =
                    templates.list(caller, caller.tenant(), name, PageRequest.of(localPage, PageRequest.MAX_SIZE));
            for (PipelineTemplate template : local.records()) {
                rows.add(new PipelineTemplateSummaryView(
                        template.id(),
                        template.name(),
                        template.description(),
                        template.templateVersion(),
                        template.options().formatVersion(),
                        template.options().maxParallelStages(),
                        template.updatedAt().toEpochMilli(),
                        false));
            }
            if (local.records().size() < PageRequest.MAX_SIZE) {
                break;
            }
            localPage++;
        }
        for (var visible : shares.visibleTemplates(caller, caller.tenant(), name, clock.instant())) {
            PipelineTemplate template = visible.template();
            rows.add(new PipelineTemplateSummaryView(
                    template.id(),
                    template.name(),
                    template.description(),
                    template.templateVersion(),
                    template.options().formatVersion(),
                    template.options().maxParallelStages(),
                    template.updatedAt().toEpochMilli(),
                    true));
        }
        rows.sort((left, right) -> {
            int byTime = Long.compare(right.updatedAtEpochMillis(), left.updatedAtEpochMillis());
            return byTime != 0 ? byTime : left.id().compareTo(right.id());
        });
        int from = (int) Math.min(page.offset(), rows.size());
        int to = Math.min(from + page.size(), rows.size());
        return PageResult.of(rows.subList(from, to), rows.size(), page);
    }

    @PostMapping
    public ResponseEntity<PipelineTemplateView> create(
            @AuthenticationPrincipal com.lightningpom.core.security.Principal caller,
            @RequestBody SavePipelineTemplate body) {
        PipelineDefinitionOptions options = PipelineTemplateApi.options(body);
        PipelineTemplate created = templates.create(
                caller,
                caller.tenant(),
                body.name(),
                body.description(),
                PipelineTemplateApi.snapshots(body.stages(), options),
                options,
                clock.instant());
        return ResponseEntity.created(URI.create("/api/v1/pipeline-templates/" + created.id()))
                .body(PipelineTemplateApi.view(created));
    }

    /**
     * The owner sees the full template; a recipient with an approved share sees the portable view with
     * placeholders instead of this tenant's resource ids (§17.10.4). Anything else stays a 404.
     */
    @GetMapping("/{templateId}")
    public ResponseEntity<?> view(
            @AuthenticationPrincipal com.lightningpom.core.security.Principal caller, @PathVariable String templateId) {
        UUID id = Uuids.repository(templateId);
        try {
            return ResponseEntity.ok(PipelineTemplateApi.view(templates.view(caller, caller.tenant(), id)));
        } catch (com.lightningpom.core.pipeline.PipelineNotFoundException _) {
            return ResponseEntity.ok(shares.portableForTemplate(caller, caller.tenant(), id, clock.instant()));
        }
    }

    @PutMapping("/{templateId}")
    public PipelineTemplateView update(
            @AuthenticationPrincipal com.lightningpom.core.security.Principal caller,
            @PathVariable String templateId,
            @RequestBody UpdatePipelineTemplate body) {
        PipelineDefinitionOptions options = PipelineTemplateApi.options(body);
        return PipelineTemplateApi.view(templates.update(
                caller,
                caller.tenant(),
                Uuids.repository(templateId),
                body.expectedVersion(),
                body.name(),
                body.description(),
                PipelineTemplateApi.snapshots(body.stages(), options),
                options,
                clock.instant()));
    }

    @DeleteMapping("/{templateId}")
    @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    public void delete(
            @AuthenticationPrincipal com.lightningpom.core.security.Principal caller, @PathVariable String templateId) {
        templates.delete(caller, caller.tenant(), Uuids.repository(templateId), clock.instant());
    }

    @PostMapping("/{templateId}/instantiate")
    public ResponseEntity<PipelineDefinitionReference> instantiate(
            @AuthenticationPrincipal com.lightningpom.core.security.Principal caller,
            @PathVariable String templateId,
            @RequestBody InstantiatePipelineTemplate body) {
        UUID id = Uuids.repository(templateId);
        PipelineDefinition created;
        try {
            created = templates.instantiate(
                    caller,
                    caller.tenant(),
                    id,
                    body.name(),
                    body.description(),
                    body.enabled(),
                    body.parameterValues(),
                    clock.instant());
        } catch (com.lightningpom.core.pipeline.PipelineNotFoundException _) {
            List<com.lightningpom.pipeline.core.pipeline.PipelineTemplatePortability.Binding> bindings =
                    body.resourceBindings() == null
                            ? List.of()
                            : body.resourceBindings().stream()
                                    .map(binding ->
                                            new com.lightningpom.pipeline.core.pipeline.PipelineTemplatePortability
                                                    .Binding(
                                                    binding.placeholder(),
                                                    binding.resourceType(),
                                                    Uuids.repository(binding.resourceId())))
                                    .toList();
            created = shares.instantiateForTemplate(
                    caller,
                    caller.tenant(),
                    id,
                    body.name(),
                    body.description(),
                    body.enabled(),
                    bindings,
                    body.parameterValues(),
                    clock.instant());
        }
        return ResponseEntity.created(URI.create("/api/v1/pipelines/" + created.id()))
                .body(new PipelineDefinitionReference(created.id()));
    }
}

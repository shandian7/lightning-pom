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

import static com.lightningpom.pipeline.controlplane.controller.PipelineApiSupport.*;

import com.lightningpom.core.Uuids;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineLimitExceededException;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.Principal;
import com.lightningpom.pipeline.controlplane.pipeline.PipelineMetrics;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineValidationResult;
import com.lightningpom.pipeline.core.pipeline.StageRefInvalidException;
import com.lightningpom.pipeline.core.usecase.ManagePipelineTemplatesUseCase;
import com.lightningpom.pipeline.core.usecase.ManagePipelinesUseCase;
import com.lightningpom.pipeline.core.usecase.RunPipelineUseCase;
import com.lightningpom.pipeline.core.usecase.SimulatePipelineUseCase;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Locale;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** Reusable pipeline definitions: create, update, import/export, validation, copy and templates. */
@RestController
@RequestMapping("/api/v1/pipelines")
@ConditionalOnProperty(name = "lightningpom.pipeline.enabled", havingValue = "true", matchIfMissing = true)
public class PipelineController {

    private final ManagePipelinesUseCase definitions;
    private final ManagePipelineTemplatesUseCase templates;
    private final PipelineFeatures features;
    private final Clock clock;
    private final ObjectMapper mapper = new ObjectMapper();

    public PipelineController(
            ManagePipelinesUseCase definitions,
            ManagePipelineTemplatesUseCase templates,
            RunPipelineUseCase runs,
            SimulatePipelineUseCase simulations,
            PipelineFeatures features,
            Clock clock,
            PipelineMetrics metrics) {
        this.definitions = definitions;
        this.templates = templates;
        this.features = features;
        this.clock = clock;
    }

    @PostMapping
    public ResponseEntity<PipelineDefinitionView> create(
            @AuthenticationPrincipal Principal caller, @RequestBody SavePipeline body) {
        PipelineDefinition created = definitions.create(caller, caller.tenant(), draft(body), clock.instant());
        return ResponseEntity.created(URI.create("/api/v1/pipelines/" + created.id()))
                .body(definitionView(created, features.graphEditor()));
    }

    @PostMapping("/import")
    public ResponseEntity<PipelineDefinitionView> importPipeline(
            @AuthenticationPrincipal Principal caller, @RequestParam("file") MultipartFile file) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new StageRefInvalidException("pipeline import file is required");
        }
        if (file.getSize() > PipelineApiSupport.MAX_IMPORT_BYTES) {
            throw new PipelineLimitExceededException("pipeline import exceeds 4 MiB");
        }
        String text = readImport(file);
        String filename = file.getOriginalFilename() == null
                ? ""
                : file.getOriginalFilename().toLowerCase(Locale.ROOT);
        SavePipeline body;
        try {
            if (filename.endsWith(".yaml") || filename.endsWith(".yml")) {
                Object loaded = new Yaml(new SafeConstructor(new LoaderOptions())).load(text);
                body = mapper.convertValue(loaded, SavePipeline.class);
            } else {
                body = mapper.readValue(text, SavePipeline.class);
            }
        } catch (JacksonException | IllegalArgumentException | YAMLException _) {
            throw new StageRefInvalidException("pipeline import is not valid JSON or YAML");
        }
        PipelineDefinition imported =
                definitions.importDefinition(caller, caller.tenant(), draft(body), clock.instant());
        return ResponseEntity.created(URI.create("/api/v1/pipelines/" + imported.id()))
                .body(definitionView(imported, features.graphEditor()));
    }

    @GetMapping
    public PageResult<PipelineDefinitionSummaryView> list(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(name = "name", required = false) String name,
            @RequestParam(name = "enabled", required = false) Boolean enabled,
            @RequestParam(name = "formatVersion", required = false) Integer formatVersion,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        boolean details = PermissionContext.current() != null
                && PermissionContext.current().allows(Action.READ_PIPELINE_DETAILS);
        return definitions
                .list(caller, caller.tenant(), name, enabled, formatVersion, PageRequest.of(current, size))
                .map(summary -> new PipelineDefinitionSummaryView(
                        summary.id(),
                        summary.name(),
                        summary.enabled(),
                        details ? summary.definitionVersion() : 0,
                        summary.formatVersion(),
                        summary.maxParallelStages(),
                        features.graphEditor(),
                        summary.lastRunStatus(),
                        details ? summary.activeRunId() : null,
                        millis(summary.lastRunAt()),
                        summary.updatedAt().toEpochMilli()));
    }

    @GetMapping("/{id}")
    public PipelineDefinitionView view(@AuthenticationPrincipal Principal caller, @PathVariable String id) {
        return definitionView(definitions.view(caller, caller.tenant(), Uuids.repository(id)), features.graphEditor());
    }

    @GetMapping("/{id}/export")
    public ResponseEntity<byte[]> export(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String id,
            @RequestParam(name = "format", defaultValue = "json") String format) {
        PipelineDefinition definition =
                definitions.exportDefinition(caller, caller.tenant(), Uuids.repository(id), clock.instant());
        PipelineDefinitionDraftView portable = draftView(draft(definition));
        boolean yaml = "yaml".equalsIgnoreCase(format) || "yml".equalsIgnoreCase(format);
        if (!yaml && !"json".equalsIgnoreCase(format)) {
            throw new StageRefInvalidException("pipeline export format must be json or yaml");
        }
        byte[] content = yaml
                ? new Yaml(new SafeConstructor(new LoaderOptions()))
                        .dump(mapper.convertValue(portable, Map.class))
                        .getBytes(StandardCharsets.UTF_8)
                : mapper.writeValueAsBytes(portable);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(yaml ? "application/yaml" : MediaType.APPLICATION_JSON_VALUE));
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename(definition.name() + (yaml ? ".yaml" : ".json"))
                .build());
        return new ResponseEntity<>(content, headers, HttpStatus.OK);
    }

    @PutMapping("/{id}")
    public PipelineDefinitionView update(
            @AuthenticationPrincipal Principal caller, @PathVariable String id, @RequestBody SavePipeline body) {
        return definitionView(
                definitions.update(caller, caller.tenant(), Uuids.repository(id), draft(body), clock.instant()),
                features.graphEditor());
    }

    @PatchMapping("/{id}")
    public PipelineDefinitionView enabled(
            @AuthenticationPrincipal Principal caller, @PathVariable String id, @RequestBody EnabledPipeline body) {
        if (body == null || body.enabled() == null) {
            throw new IllegalArgumentException("enabled is required");
        }
        return definitionView(
                definitions.setEnabled(caller, caller.tenant(), Uuids.repository(id), body.enabled(), clock.instant()),
                features.graphEditor());
    }

    @PostMapping("/{id}/validate")
    public PipelineValidationResult validate(
            @AuthenticationPrincipal Principal caller, @PathVariable String id, @RequestBody SavePipeline body) {
        requireGraphEditor(features);
        return definitions.validate(caller, caller.tenant(), Uuids.repository(id), draft(body), clock.instant());
    }

    @PostMapping("/{id}/copy")
    public ResponseEntity<PipelineDefinitionView> copy(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String id,
            @RequestBody(required = false) CopyPipeline body) {
        if (body == null || body.name() == null || body.name().isBlank()) {
            throw new IllegalArgumentException("copy name is required");
        }
        PipelineDefinition copied =
                definitions.copy(caller, caller.tenant(), Uuids.repository(id), body.name(), clock.instant());
        return ResponseEntity.created(URI.create("/api/v1/pipelines/" + copied.id()))
                .body(definitionView(copied, features.graphEditor()));
    }

    @PostMapping("/{id}/templates")
    public ResponseEntity<PipelineTemplateReference> saveAsTemplate(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String id,
            @RequestBody SaveDefinitionTemplate body) {
        var created = templates.saveFromDefinition(
                caller, caller.tenant(), Uuids.repository(id), body.name(), body.description(), clock.instant());
        return ResponseEntity.created(URI.create("/api/v1/pipeline-templates/" + created.id()))
                .body(new PipelineTemplateReference(created.id()));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal Principal caller, @PathVariable String id) {
        definitions.delete(caller, caller.tenant(), Uuids.repository(id), clock.instant());
    }
}

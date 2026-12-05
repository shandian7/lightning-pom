package com.lightningpom.controlplane.controller;

import com.lightningpom.controlplane.pipeline.PipelineMetrics;
import com.lightningpom.core.Uuids;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.pipeline.PipelineApprovalPolicy;
import com.lightningpom.core.pipeline.PipelineConcurrency;
import com.lightningpom.core.pipeline.PipelineDagDisabledException;
import com.lightningpom.core.pipeline.PipelineDefinition;
import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineDefinitionRevision;
import com.lightningpom.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.core.pipeline.PipelineDependency;
import com.lightningpom.core.pipeline.PipelineDraft;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineJoin;
import com.lightningpom.core.pipeline.PipelineJson;
import com.lightningpom.core.pipeline.PipelineLimitExceededException;
import com.lightningpom.core.pipeline.PipelineMatrix;
import com.lightningpom.core.pipeline.PipelineOutput;
import com.lightningpom.core.pipeline.PipelineParameter;
import com.lightningpom.core.pipeline.PipelineRepeat;
import com.lightningpom.core.pipeline.PipelineRetry;
import com.lightningpom.core.pipeline.PipelineRunIf;
import com.lightningpom.core.pipeline.PipelineRunPage;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineSimulationRequest;
import com.lightningpom.core.pipeline.PipelineSimulationResult;
import com.lightningpom.core.pipeline.PipelineStageConfig;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineStageOrchestration;
import com.lightningpom.core.pipeline.PipelineStageViewSource;
import com.lightningpom.core.pipeline.PipelineStartResult;
import com.lightningpom.core.pipeline.PipelineSubPipeline;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.core.pipeline.PipelineValidationResult;
import com.lightningpom.core.pipeline.StageRefInvalidException;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.ManagePipelineTemplatesUseCase;
import com.lightningpom.core.usecase.ManagePipelinesUseCase;
import com.lightningpom.core.usecase.RunPipelineUseCase;
import com.lightningpom.core.usecase.SimulatePipelineUseCase;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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

/** Reusable pipeline definitions and their OBSERVER-safe run history. */
@RestController
@RequestMapping("/api/v1/pipelines")
@ConditionalOnProperty(name = "lightningpom.pipeline.enabled", havingValue = "true", matchIfMissing = true)
public class PipelineController {

    private static final int MAX_IMPORT_BYTES = 4 * 1024 * 1024;

    private final ManagePipelinesUseCase definitions;
    private final ManagePipelineTemplatesUseCase templates;
    private final RunPipelineUseCase runs;
    private final SimulatePipelineUseCase simulations;
    private final PipelineFeatures features;
    private final Clock clock;
    private final PipelineMetrics metrics;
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
        this.runs = runs;
        this.simulations = simulations;
        this.features = features;
        this.clock = clock;
        this.metrics = metrics;
    }

    @PostMapping
    public ResponseEntity<PipelineDefinitionView> create(
            @AuthenticationPrincipal Principal caller, @RequestBody SavePipeline body) {
        PipelineDefinition created = definitions.create(caller, caller.tenant(), draft(body), clock.instant());
        return ResponseEntity.created(URI.create("/api/v1/pipelines/" + created.id()))
                .body(view(created));
    }

    @PostMapping("/import")
    public ResponseEntity<PipelineDefinitionView> importPipeline(
            @AuthenticationPrincipal Principal caller, @RequestParam("file") MultipartFile file) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new StageRefInvalidException("pipeline import file is required");
        }
        if (file.getSize() > MAX_IMPORT_BYTES) {
            throw new PipelineLimitExceededException("pipeline import exceeds 4 MiB");
        }
        String text = readImport(file);
        String filename = file.getOriginalFilename() == null
                ? ""
                : file.getOriginalFilename().toLowerCase();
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
                .body(view(imported));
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
        return view(definitions.view(caller, caller.tenant(), Uuids.repository(id)));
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

    @GetMapping("/{id}/revisions")
    public PageResult<PipelineRevisionView> revisions(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String id,
            @RequestParam(name = "beforeVersion", required = false) Long beforeVersion,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        return definitions
                .revisions(caller, caller.tenant(), Uuids.repository(id), beforeVersion, PageRequest.of(current, size))
                .map(revision -> revisionView(revision));
    }

    @GetMapping("/{id}/revisions/{version}")
    public PipelineRevisionView revision(
            @AuthenticationPrincipal Principal caller, @PathVariable String id, @PathVariable int version) {
        return revisionView(definitions.revision(caller, caller.tenant(), Uuids.repository(id), version));
    }

    @PostMapping("/{id}/revisions/{version}/restore")
    public ResponseEntity<PipelineDefinitionView> restoreRevision(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String id,
            @PathVariable int version,
            @RequestBody(required = false) RestorePipelineRevision body) {
        PipelineDefinitionRevision revision =
                definitions.revision(caller, caller.tenant(), Uuids.repository(id), version);
        PipelineDefinitionSnapshot snapshot;
        try {
            snapshot = mapper.readValue(revision.definitionJson(), PipelineDefinitionSnapshot.class);
        } catch (JacksonException invalid) {
            throw new IllegalStateException("stored pipeline revision is invalid", invalid);
        }
        PipelineDefinition restored = definitions.restore(
                caller,
                caller.tenant(),
                Uuids.repository(id),
                snapshot,
                body == null ? null : body.name(),
                body == null ? null : body.changeSummary(),
                clock.instant());
        return ResponseEntity.created(URI.create("/api/v1/pipelines/" + restored.id()))
                .body(view(restored));
    }

    @PutMapping("/{id}")
    public PipelineDefinitionView update(
            @AuthenticationPrincipal Principal caller, @PathVariable String id, @RequestBody SavePipeline body) {
        return view(definitions.update(caller, caller.tenant(), Uuids.repository(id), draft(body), clock.instant()));
    }

    @PatchMapping("/{id}")
    public PipelineDefinitionView enabled(
            @AuthenticationPrincipal Principal caller, @PathVariable String id, @RequestBody EnabledPipeline body) {
        if (body == null || body.enabled() == null) {
            throw new IllegalArgumentException("enabled is required");
        }
        return view(
                definitions.setEnabled(caller, caller.tenant(), Uuids.repository(id), body.enabled(), clock.instant()));
    }

    @PostMapping("/{id}/validate")
    public PipelineValidationResult validate(
            @AuthenticationPrincipal Principal caller, @PathVariable String id, @RequestBody SavePipeline body) {
        requireGraphEditor();
        return definitions.validate(caller, caller.tenant(), Uuids.repository(id), draft(body), clock.instant());
    }

    @PostMapping("/{id}/simulate")
    public PipelineSimulationView simulate(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String id,
            @RequestBody(required = false) SimulatePipeline body) {
        requireGraphEditor();
        PipelineSimulationResult result = simulations.simulate(
                caller,
                caller.tenant(),
                Uuids.repository(id),
                new PipelineSimulationRequest(
                        body == null ? null : body.parameters(),
                        body == null ? null : body.statuses(),
                        body == null ? null : body.outputs(),
                        body != null && Boolean.TRUE.equals(body.dryRun())),
                clock.instant());
        return new PipelineSimulationView(
                result.simulationId(),
                result.definitionId(),
                result.topologicalOrder(),
                result.readyWaves(),
                result.criticalPath(),
                result.conditionResults(),
                result.joinResults(),
                result.expectedConcurrencyPeak(),
                result.matrixInstances(),
                result.loopInstances(),
                result.warnings(),
                result.errors(),
                result.dryRun(),
                result.createdAt().toEpochMilli(),
                result.expiresAt().toEpochMilli());
    }

    @PostMapping("/{id}/upgrade-format")
    public PipelineDefinitionDraftView upgradeFormat(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String id,
            @RequestBody UpgradePipelineFormat body) {
        if (body == null || body.toVersion() == null) {
            throw new IllegalArgumentException("toVersion is required");
        }
        return draftView(definitions.upgradeFormat(
                caller, caller.tenant(), Uuids.repository(id), body.toVersion(), clock.instant()));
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
                .body(view(copied));
    }

    @PostMapping("/{id}/templates")
    public ResponseEntity<PipelineTemplateController.PipelineTemplateReference> saveAsTemplate(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String id,
            @RequestBody PipelineTemplateController.SaveDefinitionTemplate body) {
        var created = templates.saveFromDefinition(
                caller, caller.tenant(), Uuids.repository(id), body.name(), body.description(), clock.instant());
        return ResponseEntity.created(URI.create("/api/v1/pipeline-templates/" + created.id()))
                .body(new PipelineTemplateController.PipelineTemplateReference(created.id()));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal Principal caller, @PathVariable String id) {
        definitions.delete(caller, caller.tenant(), Uuids.repository(id), clock.instant());
    }

    @PostMapping("/{id}/runs")
    public ResponseEntity<PipelineRunAccepted> start(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String id,
            @RequestBody(required = false) StartPipelineRun body) {
        if (body == null || !"MANUAL".equals(body.triggerSource())) {
            throw new IllegalArgumentException("triggerSource must be MANUAL");
        }
        boolean dryRun = body != null && Boolean.TRUE.equals(body.dryRun());
        Instant started = clock.instant();
        PipelineStartResult result;
        try {
            result = dryRun
                    ? runs.startDryRun(
                            caller,
                            caller.tenant(),
                            Uuids.repository(id),
                            body.parameters(),
                            body.priority() == null ? 5 : body.priority(),
                            body.idempotencyKey(),
                            started)
                    : runs.start(
                            caller,
                            caller.tenant(),
                            Uuids.repository(id),
                            body.parameters(),
                            body.priority() == null ? 5 : body.priority(),
                            body.idempotencyKey(),
                            started);
        } finally {
            metrics.triggerEnqueued(Duration.between(started, clock.instant()));
        }
        return ResponseEntity.status(result.replayed() ? HttpStatus.OK : HttpStatus.ACCEPTED)
                .location(URI.create("/api/v1/pipeline-runs/" + result.run().id()))
                .body(new PipelineRunAccepted(result.run().id()));
    }

    @GetMapping("/{id}/runs")
    public PipelineRunHistoryView history(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String id,
            @RequestParam(name = "beforeRunNo", required = false) Long beforeRunNo,
            @RequestParam(name = "limit", defaultValue = "20") int limit) {
        PipelineRunPage page = definitions.history(caller, caller.tenant(), Uuids.repository(id), beforeRunNo, limit);
        boolean details = PermissionContext.current() != null
                && PermissionContext.current().allows(Action.READ_PIPELINE_DETAILS);
        List<PipelineRunSummaryView> records = page.records().stream()
                .map(run -> new PipelineRunSummaryView(
                        details ? run.id() : null,
                        run.runNo(),
                        run.status(),
                        run.triggerSource(),
                        millis(run.startedAt()),
                        millis(run.endedAt())))
                .toList();
        return new PipelineRunHistoryView(records, page.nextBeforeRunNo());
    }

    private static Long millis(Instant at) {
        return at == null ? null : at.toEpochMilli();
    }

    private static String readImport(MultipartFile file) throws IOException {
        try (InputStream input = file.getInputStream();
                ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) {
                if (output.size() + read > MAX_IMPORT_BYTES) {
                    throw new PipelineLimitExceededException("pipeline import exceeds 4 MiB");
                }
                output.write(buffer, 0, read);
            }
            return output.toString(StandardCharsets.UTF_8);
        }
    }

    private static PipelineDraft draft(PipelineDefinition definition) {
        return new PipelineDraft(
                definition.name(),
                definition.description(),
                definition.enabled(),
                definition.stages().stream().map(PipelineDraft.Stage::from).toList(),
                definition.options());
    }

    private static PipelineDraft draft(SavePipeline body) {
        if (body == null || body.stages() == null) {
            throw new StageRefInvalidException("pipeline stages are required");
        }
        int formatVersion = body.formatVersion() == null ? 1 : body.formatVersion();
        PipelineDefinitionOptions options = new PipelineDefinitionOptions(
                formatVersion,
                body.maxParallelStages() == null ? 8 : body.maxParallelStages(),
                body.maxParallelInstances() == null ? 100 : body.maxParallelInstances(),
                body.defaultFailurePolicy() == null
                        ? (formatVersion == 2 ? PipelineFailurePolicy.STOP_PIPELINE : PipelineFailurePolicy.STOP)
                        : body.defaultFailurePolicy(),
                body.runTimeoutSeconds() == null ? 86400 : body.runTimeoutSeconds(),
                parameters(body.parameters()),
                body.concurrency());
        List<PipelineDraft.Stage> stages = new ArrayList<>();
        List<SaveStage> declared = body.stages();
        for (int index = 0; index < declared.size(); index++) {
            SaveStage stage = declared.get(index);
            if (stage.config() == null || stage.kind() == null) {
                throw new StageRefInvalidException("every stage needs kind and config");
            }
            PipelineFailurePolicy failurePolicy =
                    stage.failurePolicy() == null ? options.defaultFailurePolicy() : stage.failurePolicy();
            stages.add(new PipelineDraft.Stage(
                    stage.stageKey(),
                    stage.kind(),
                    stage.positionIndex() == null ? index : stage.positionIndex(),
                    stage.configVersion() == null ? 1 : stage.configVersion(),
                    stage.config(),
                    PipelineJson.writeConfig(stage.config()),
                    failurePolicy,
                    stage.runIf() == null
                            ? (stage.kind() == PipelineStageKind.NOTIFY
                                    ? PipelineRunIf.ALWAYS
                                    : PipelineRunIf.ON_SUCCESS)
                            : stage.runIf(),
                    timeout(stage.kind(), stage.timeoutSeconds()),
                    stage.enabled() == null || stage.enabled(),
                    stage.parallelGroup(),
                    stage.dependsOn(),
                    new PipelineStageOrchestration(
                            stage.when(),
                            stage.join(),
                            stage.retry(),
                            stage.matrix(),
                            stage.repeat(),
                            stage.pipeline(),
                            stage.outputs(),
                            stage.concurrencyKey(),
                            stage.approval())));
        }
        return new PipelineDraft(
                body.name(), body.description(), body.enabled() == null || body.enabled(), stages, options);
    }

    private static List<PipelineParameter> parameters(List<PipelineParameterPayload> parameters) {
        return parameters == null
                ? List.of()
                : parameters.stream().map(PipelineParameterPayload::toCore).toList();
    }

    private static int timeout(PipelineStageKind kind, Integer requested) {
        if (requested != null) {
            return requested;
        }
        return switch (kind) {
            case BUILD -> 2100;
            case SCRIPT, NOTIFY -> 60;
            case RELEASE, PIPELINE -> 3600;
            case APPROVAL -> 3600;
        };
    }

    /** The workbench routes have no meaning without the editor; a capability bit alone is not a gate. */
    private void requireGraphEditor() {
        if (!features.graphEditor()) {
            throw new PipelineDagDisabledException("the pipeline graph editor is disabled");
        }
    }

    private PipelineDefinitionView view(PipelineDefinition definition) {
        PipelineDefinitionOptions options = definition.options();
        return new PipelineDefinitionView(
                definition.id(),
                definition.name(),
                definition.description(),
                definition.enabled(),
                definition.definitionVersion(),
                options.formatVersion(),
                options.maxParallelStages(),
                options.maxParallelInstances(),
                features.graphEditor(),
                options.defaultFailurePolicy(),
                options.runTimeoutSeconds(),
                options.parameters().stream().map(PipelineParameterPayload::of).toList(),
                options.concurrency(),
                definition.nextRunNo(),
                definition.createdAt().toEpochMilli(),
                definition.updatedAt().toEpochMilli(),
                definition.stages().stream()
                        .map(PipelineStageDefinitionView::from)
                        .toList());
    }

    private PipelineRevisionView revisionView(PipelineDefinitionRevision revision) {
        PipelineDefinitionSnapshot snapshot;
        try {
            snapshot = mapper.readValue(revision.definitionJson(), PipelineDefinitionSnapshot.class);
        } catch (JacksonException invalid) {
            throw new IllegalStateException("stored pipeline revision is invalid", invalid);
        }
        return new PipelineRevisionView(
                revision.definitionId(),
                revision.version(),
                snapshot,
                revision.changeSummary(),
                revision.createdBy(),
                revision.createdAt().toEpochMilli());
    }

    private static PipelineDefinitionDraftView draftView(PipelineDraft draft) {
        PipelineDefinitionOptions options = draft.options();
        return new PipelineDefinitionDraftView(
                draft.name(),
                draft.description(),
                draft.enabled(),
                options.formatVersion(),
                options.maxParallelStages(),
                options.maxParallelInstances(),
                options.defaultFailurePolicy(),
                options.runTimeoutSeconds(),
                options.parameters().stream().map(PipelineParameterPayload::of).toList(),
                options.concurrency(),
                draft.stages().stream().map(PipelineStageDefinitionView::from).toList());
    }

    public record SavePipeline(
            String name,
            String description,
            Boolean enabled,
            Integer formatVersion,
            Integer maxParallelStages,
            Integer maxParallelInstances,
            PipelineFailurePolicy defaultFailurePolicy,
            Integer runTimeoutSeconds,
            List<PipelineParameterPayload> parameters,
            PipelineConcurrency concurrency,
            List<SaveStage> stages) {}

    public record SaveStage(
            String stageKey,
            PipelineStageKind kind,
            Integer positionIndex,
            Integer configVersion,
            PipelineStageConfig config,
            PipelineFailurePolicy failurePolicy,
            PipelineRunIf runIf,
            Integer timeoutSeconds,
            Boolean enabled,
            String parallelGroup,
            List<PipelineDependency> dependsOn,
            String when,
            PipelineJoin join,
            PipelineRetry retry,
            PipelineMatrix matrix,
            PipelineRepeat repeat,
            PipelineSubPipeline pipeline,
            List<PipelineOutput> outputs,
            String concurrencyKey,
            PipelineApprovalPolicy approval) {}

    public record EnabledPipeline(Boolean enabled) {}

    public record CopyPipeline(String name) {}

    public record UpgradePipelineFormat(Integer toVersion) {}

    public record PipelineRevisionView(
            UUID definitionId,
            int version,
            PipelineDefinitionSnapshot definitionSnapshot,
            String changeSummary,
            String createdBy,
            long createdAtEpochMillis) {}

    public record RestorePipelineRevision(String name, String changeSummary) {}

    public record PipelineSimulationView(
            UUID simulationId,
            UUID definitionId,
            List<String> topologicalOrder,
            List<List<String>> readyWaves,
            List<String> criticalPath,
            Map<String, String> conditionResults,
            Map<String, String> joinResults,
            int expectedConcurrencyPeak,
            int matrixInstances,
            int loopInstances,
            List<String> warnings,
            List<String> errors,
            boolean dryRun,
            long createdAtEpochMillis,
            long expiresAtEpochMillis) {}

    public record SimulatePipeline(
            Map<String, Object> parameters,
            Map<String, String> statuses,
            Map<String, Map<String, Object>> outputs,
            Boolean dryRun) {}

    public record StartPipelineRun(
            String triggerSource,
            String idempotencyKey,
            Map<String, Object> parameters,
            Integer priority,
            Boolean dryRun) {}

    public record PipelineRunAccepted(UUID id) {}

    public record PipelineDefinitionSummaryView(
            UUID id,
            String name,
            boolean enabled,
            int definitionVersion,
            int formatVersion,
            int maxParallelStages,
            boolean graphEditorEnabled,
            PipelineRunStatus lastRunStatus,
            UUID activeRunId,
            Long lastRunAtEpochMillis,
            long updatedAtEpochMillis) {}

    public record PipelineDefinitionView(
            UUID id,
            String name,
            String description,
            boolean enabled,
            int definitionVersion,
            int formatVersion,
            int maxParallelStages,
            int maxParallelInstances,
            boolean graphEditorEnabled,
            PipelineFailurePolicy defaultFailurePolicy,
            int runTimeoutSeconds,
            List<PipelineParameterPayload> parameters,
            PipelineConcurrency concurrency,
            long nextRunNo,
            long createdAtEpochMillis,
            long updatedAtEpochMillis,
            List<PipelineStageDefinitionView> stages) {}

    public record PipelineDefinitionDraftView(
            String name,
            String description,
            boolean enabled,
            int formatVersion,
            int maxParallelStages,
            int maxParallelInstances,
            PipelineFailurePolicy defaultFailurePolicy,
            int runTimeoutSeconds,
            List<PipelineParameterPayload> parameters,
            PipelineConcurrency concurrency,
            List<PipelineStageDefinitionView> stages) {}

    public record PipelineStageDefinitionView(
            String stageKey,
            PipelineStageKind kind,
            int positionIndex,
            int configVersion,
            PipelineStageConfig config,
            String configJson,
            PipelineFailurePolicy failurePolicy,
            PipelineRunIf runIf,
            int timeoutSeconds,
            boolean enabled,
            String parallelGroup,
            List<PipelineDependency> dependsOn,
            String when,
            PipelineJoin join,
            PipelineRetry retry,
            PipelineMatrix matrix,
            PipelineRepeat repeat,
            PipelineSubPipeline pipeline,
            List<PipelineOutput> outputs,
            String concurrencyKey,
            PipelineApprovalPolicy approval) {

        public static PipelineStageDefinitionView from(PipelineStageViewSource stage) {
            return new PipelineStageDefinitionView(
                    stage.stageKey(),
                    stage.kind(),
                    stage.positionIndex(),
                    stage.configVersion(),
                    stage.config(),
                    stage.configJson(),
                    stage.failurePolicy(),
                    stage.runIf(),
                    stage.timeoutSeconds(),
                    stage.enabled(),
                    stage.parallelGroup(),
                    stage.dependsOn(),
                    stage.orchestration().when(),
                    stage.orchestration().join().declared()
                            ? stage.orchestration().join()
                            : PipelineJoin.all(),
                    stage.orchestration().retry(),
                    stage.orchestration().matrix(),
                    stage.orchestration().repeat(),
                    stage.orchestration().pipeline(),
                    stage.orchestration().outputs(),
                    stage.orchestration().concurrencyKey(),
                    stage.orchestration().approval());
        }
    }

    public record PipelineRunSummaryView(
            UUID id,
            long runNo,
            PipelineRunStatus status,
            PipelineTriggerSource triggerSource,
            Long startedAtEpochMillis,
            Long endedAtEpochMillis) {}

    public record PipelineRunHistoryView(List<PipelineRunSummaryView> records, long nextBeforeRunNo) {
        public PipelineRunHistoryView {
            records = List.copyOf(records);
        }
    }
}

package com.lightningpom.controlplane.controller;

import com.lightningpom.core.Uuids;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.pipeline.PipelineDefinition;
import com.lightningpom.core.pipeline.PipelineDraft;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineJson;
import com.lightningpom.core.pipeline.PipelineRunIf;
import com.lightningpom.core.pipeline.PipelineRunPage;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStageConfig;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineStartResult;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.core.pipeline.StageRefInvalidException;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.ManagePipelineTemplatesUseCase;
import com.lightningpom.core.usecase.ManagePipelinesUseCase;
import com.lightningpom.core.usecase.RunPipelineUseCase;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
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

/** Reusable pipeline definitions and their OBSERVER-safe run history. */
@RestController
@RequestMapping("/api/v1/pipelines")
@ConditionalOnProperty(name = "lightningpom.pipeline.enabled", havingValue = "true", matchIfMissing = true)
public class PipelineController {

    private final ManagePipelinesUseCase definitions;
    private final ManagePipelineTemplatesUseCase templates;
    private final RunPipelineUseCase runs;
    private final Clock clock;

    public PipelineController(
            ManagePipelinesUseCase definitions,
            ManagePipelineTemplatesUseCase templates,
            RunPipelineUseCase runs,
            Clock clock) {
        this.definitions = definitions;
        this.templates = templates;
        this.runs = runs;
        this.clock = clock;
    }

    @PostMapping
    public ResponseEntity<PipelineDefinitionView> create(
            @AuthenticationPrincipal Principal caller, @RequestBody SavePipeline body) {
        PipelineDefinition created = definitions.create(caller, caller.tenant(), draft(body), clock.instant());
        return ResponseEntity.created(URI.create("/api/v1/pipelines/" + created.id()))
                .body(view(created));
    }

    @GetMapping
    public PageResult<PipelineDefinitionSummaryView> list(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(name = "name", required = false) String name,
            @RequestParam(name = "enabled", required = false) Boolean enabled,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        boolean details = PermissionContext.current() != null
                && PermissionContext.current().allows(Action.READ_PIPELINE_DETAILS);
        return definitions
                .list(caller, caller.tenant(), name, enabled, PageRequest.of(current, size))
                .map(summary -> new PipelineDefinitionSummaryView(
                        summary.id(),
                        summary.name(),
                        summary.enabled(),
                        details ? summary.definitionVersion() : 0,
                        summary.lastRunStatus(),
                        details ? summary.activeRunId() : null,
                        millis(summary.lastRunAt()),
                        summary.updatedAt().toEpochMilli()));
    }

    @GetMapping("/{id}")
    public PipelineDefinitionView view(@AuthenticationPrincipal Principal caller, @PathVariable String id) {
        return view(definitions.view(caller, caller.tenant(), Uuids.repository(id)));
    }

    @PutMapping("/{id}")
    public PipelineDefinitionView update(
            @AuthenticationPrincipal Principal caller, @PathVariable String id, @RequestBody SavePipeline body) {
        return view(definitions.update(caller, caller.tenant(), Uuids.repository(id), draft(body), clock.instant()));
    }

    @PatchMapping("/{id}")
    public PipelineDefinitionView enabled(
            @AuthenticationPrincipal Principal caller, @PathVariable String id, @RequestBody EnabledPipeline body) {
        // A body without the field is refused rather than read as false: "disable this" is a destructive
        // toggle, and a typo in the field name must not be the thing that turns a pipeline off.
        if (body == null || body.enabled() == null) {
            throw new IllegalArgumentException("enabled is required");
        }
        return view(
                definitions.setEnabled(caller, caller.tenant(), Uuids.repository(id), body.enabled(), clock.instant()));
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
        PipelineStartResult result = runs.start(
                caller,
                caller.tenant(),
                Uuids.repository(id),
                body == null ? null : body.idempotencyKey(),
                clock.instant());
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

    private static PipelineDraft draft(SavePipeline body) {
        if (body == null || body.stages() == null) {
            throw new StageRefInvalidException("pipeline stages are required");
        }
        // A stage that names no position takes the place it was sent in: the list order is the order the
        // operator wrote, and an absent number is not an error worth a 500.
        List<PipelineDraft.Stage> stages = new ArrayList<>();
        List<SaveStage> declared = body.stages();
        for (int index = 0; index < declared.size(); index++) {
            SaveStage stage = declared.get(index);
            if (stage.config() == null || stage.kind() == null) {
                throw new StageRefInvalidException("every stage needs kind and config");
            }
            stages.add(new PipelineDraft.Stage(
                    stage.stageKey(),
                    stage.kind(),
                    stage.positionIndex() == null ? index : stage.positionIndex(),
                    stage.configVersion() == null ? 1 : stage.configVersion(),
                    stage.config(),
                    PipelineJson.writeConfig(stage.config()),
                    stage.failurePolicy() == null ? PipelineFailurePolicy.STOP : stage.failurePolicy(),
                    stage.runIf() == null
                            ? (stage.kind() == PipelineStageKind.NOTIFY
                                    ? PipelineRunIf.ALWAYS
                                    : PipelineRunIf.ON_SUCCESS)
                            : stage.runIf(),
                    timeout(stage.kind(), stage.timeoutSeconds()),
                    stage.enabled() == null || stage.enabled(),
                    stage.parallelGroup()));
        }
        return new PipelineDraft(body.name(), body.description(), body.enabled() == null || body.enabled(), stages);
    }

    private static int timeout(PipelineStageKind kind, Integer requested) {
        if (requested != null) {
            return requested;
        }
        return switch (kind) {
            case BUILD -> 2100;
            case SCRIPT, NOTIFY -> 60;
            case RELEASE -> 3600;
            case APPROVAL -> 3600;
        };
    }

    private static PipelineDefinitionView view(PipelineDefinition definition) {
        return new PipelineDefinitionView(
                definition.id(),
                definition.name(),
                definition.description(),
                definition.enabled(),
                definition.definitionVersion(),
                definition.nextRunNo(),
                definition.createdAt().toEpochMilli(),
                definition.updatedAt().toEpochMilli(),
                definition.stages().stream()
                        .map(stage -> new PipelineStageDefinitionView(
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
                                stage.parallelGroup()))
                        .toList());
    }

    public record SavePipeline(String name, String description, Boolean enabled, List<SaveStage> stages) {}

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
            String parallelGroup) {}

    public record EnabledPipeline(Boolean enabled) {}

    public record CopyPipeline(String name) {}

    public record StartPipelineRun(String triggerSource, String idempotencyKey) {}

    public record PipelineRunAccepted(UUID id) {}

    public record PipelineDefinitionSummaryView(
            UUID id,
            String name,
            boolean enabled,
            int definitionVersion,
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
            long nextRunNo,
            long createdAtEpochMillis,
            long updatedAtEpochMillis,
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
            String parallelGroup) {}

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

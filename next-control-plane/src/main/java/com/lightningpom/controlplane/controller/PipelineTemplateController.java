package com.lightningpom.controlplane.controller;

import com.lightningpom.core.Uuids;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.pipeline.PipelineApprovalPolicy;
import com.lightningpom.core.pipeline.PipelineConcurrency;
import com.lightningpom.core.pipeline.PipelineDefinition;
import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineDependency;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineJoin;
import com.lightningpom.core.pipeline.PipelineJson;
import com.lightningpom.core.pipeline.PipelineMatrix;
import com.lightningpom.core.pipeline.PipelineOutput;
import com.lightningpom.core.pipeline.PipelineParameter;
import com.lightningpom.core.pipeline.PipelineRepeat;
import com.lightningpom.core.pipeline.PipelineRetry;
import com.lightningpom.core.pipeline.PipelineRunIf;
import com.lightningpom.core.pipeline.PipelineStageConfig;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineStageOrchestration;
import com.lightningpom.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.core.pipeline.PipelineStageViewSource;
import com.lightningpom.core.pipeline.PipelineSubPipeline;
import com.lightningpom.core.pipeline.PipelineTemplate;
import com.lightningpom.core.pipeline.PipelineValidator;
import com.lightningpom.core.pipeline.StageRefInvalidException;
import com.lightningpom.core.usecase.ManagePipelineTemplatesUseCase;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
    private final com.lightningpom.core.usecase.ManagePipelineTemplateSharesUseCase shares;
    private final Clock clock;

    public PipelineTemplateController(
            ManagePipelineTemplatesUseCase templates,
            com.lightningpom.core.usecase.ManagePipelineTemplateSharesUseCase shares,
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
        PipelineDefinitionOptions options = options(body);
        PipelineTemplate created = templates.create(
                caller,
                caller.tenant(),
                body.name(),
                body.description(),
                snapshots(body.stages(), options),
                options,
                clock.instant());
        return ResponseEntity.created(URI.create("/api/v1/pipeline-templates/" + created.id()))
                .body(view(created));
    }

    /**
     * The owner sees the full template; a recipient with an approved share sees the portable view with
     * placeholders instead of this tenant's resource ids (§17.10.4). Anything else stays a 404.
     */
    @GetMapping("/{templateId}")
    public ResponseEntity<?> view(
            @AuthenticationPrincipal com.lightningpom.core.security.Principal caller, @PathVariable String templateId) {
        java.util.UUID id = Uuids.repository(templateId);
        try {
            return ResponseEntity.ok(view(templates.view(caller, caller.tenant(), id)));
        } catch (com.lightningpom.core.pipeline.PipelineNotFoundException notMine) {
            return ResponseEntity.ok(shares.portableForTemplate(caller, caller.tenant(), id, clock.instant()));
        }
    }

    @PutMapping("/{templateId}")
    public PipelineTemplateView update(
            @AuthenticationPrincipal com.lightningpom.core.security.Principal caller,
            @PathVariable String templateId,
            @RequestBody UpdatePipelineTemplate body) {
        PipelineDefinitionOptions options = options(body);
        return view(templates.update(
                caller,
                caller.tenant(),
                Uuids.repository(templateId),
                body.expectedVersion(),
                body.name(),
                body.description(),
                snapshots(body.stages(), options),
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
        } catch (com.lightningpom.core.pipeline.PipelineNotFoundException notMine) {
            List<com.lightningpom.core.pipeline.PipelineTemplatePortability.Binding> bindings = body.resourceBindings()
                            == null
                    ? List.of()
                    : body.resourceBindings().stream()
                            .map(binding -> new com.lightningpom.core.pipeline.PipelineTemplatePortability.Binding(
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

    private static PipelineDefinitionOptions options(TemplateOptions body) {
        int formatVersion = body.formatVersion() == null ? 1 : body.formatVersion();
        return new PipelineDefinitionOptions(
                formatVersion,
                body.maxParallelStages() == null ? 8 : body.maxParallelStages(),
                body.maxParallelInstances() == null ? 100 : body.maxParallelInstances(),
                body.defaultFailurePolicy() == null
                        ? (formatVersion == 2 ? PipelineFailurePolicy.STOP_PIPELINE : PipelineFailurePolicy.STOP)
                        : body.defaultFailurePolicy(),
                body.runTimeoutSeconds() == null ? 86400 : body.runTimeoutSeconds(),
                parameters(body.parameters()),
                body.concurrency());
    }

    private static List<PipelineParameter> parameters(List<PipelineParameterPayload> parameters) {
        return parameters == null
                ? List.of()
                : parameters.stream().map(PipelineParameterPayload::toCore).toList();
    }

    private static List<PipelineStageSnapshot> snapshots(
            List<SavePipelineTemplateStage> input, PipelineDefinitionOptions options) {
        if (input == null) {
            throw new StageRefInvalidException("template stages are required");
        }
        List<PipelineStageSnapshot> out = new ArrayList<>(input.size());
        for (int index = 0; index < input.size(); index++) {
            SavePipelineTemplateStage stage = input.get(index);
            if (stage.config() == null || stage.kind() == null) {
                throw new StageRefInvalidException("every template stage needs kind and config");
            }
            String configJson = PipelineJson.writeConfig(stage.config());
            if (configJson.getBytes(StandardCharsets.UTF_8).length > PipelineValidator.MAX_CONFIG_BYTES) {
                throw new StageRefInvalidException("stage config_json exceeds 16 KiB");
            }
            int timeout = stage.timeoutSeconds() == null
                    ? defaultTimeout(stage.kind(), stage.config())
                    : stage.timeoutSeconds();
            out.add(new PipelineStageSnapshot(
                    stage.stageKey(),
                    stage.kind(),
                    stage.positionIndex() == null ? index : stage.positionIndex(),
                    stage.configVersion() == null ? 1 : stage.configVersion(),
                    stage.config(),
                    stage.failurePolicy() == null ? options.defaultFailurePolicy() : stage.failurePolicy(),
                    stage.runIf() == null ? PipelineRunIf.ON_SUCCESS : stage.runIf(),
                    timeout,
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
        return List.copyOf(out);
    }

    private static int defaultTimeout(PipelineStageKind kind, PipelineStageConfig config) {
        if (kind == PipelineStageKind.APPROVAL && config.approvalTimeoutSeconds() != null) {
            return config.approvalTimeoutSeconds();
        }
        return switch (kind) {
            case BUILD -> 2100;
            case SCRIPT, NOTIFY -> 60;
            case RELEASE, PIPELINE -> 3600;
            case APPROVAL -> 3600;
        };
    }

    private static PipelineTemplateView view(PipelineTemplate template) {
        PipelineDefinitionOptions options = template.options();
        return new PipelineTemplateView(
                template.id(),
                template.name(),
                template.description(),
                template.templateVersion(),
                options.formatVersion(),
                options.maxParallelStages(),
                options.maxParallelInstances(),
                options.defaultFailurePolicy(),
                options.runTimeoutSeconds(),
                options.parameters().stream().map(PipelineParameterPayload::of).toList(),
                options.concurrency(),
                template.stages().stream().map(PipelineTemplateStageView::from).toList(),
                template.createdAt().toEpochMilli(),
                template.updatedAt().toEpochMilli());
    }

    public interface TemplateOptions {
        Integer formatVersion();

        Integer maxParallelStages();

        Integer maxParallelInstances();

        PipelineFailurePolicy defaultFailurePolicy();

        Integer runTimeoutSeconds();

        List<PipelineParameterPayload> parameters();

        PipelineConcurrency concurrency();
    }

    public record SavePipelineTemplate(
            String name,
            String description,
            Integer formatVersion,
            Integer maxParallelStages,
            Integer maxParallelInstances,
            PipelineFailurePolicy defaultFailurePolicy,
            Integer runTimeoutSeconds,
            List<PipelineParameterPayload> parameters,
            PipelineConcurrency concurrency,
            List<SavePipelineTemplateStage> stages)
            implements TemplateOptions {}

    public record SavePipelineTemplateStage(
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

    public record UpdatePipelineTemplate(
            long expectedVersion,
            String name,
            String description,
            Integer formatVersion,
            Integer maxParallelStages,
            Integer maxParallelInstances,
            PipelineFailurePolicy defaultFailurePolicy,
            Integer runTimeoutSeconds,
            List<PipelineParameterPayload> parameters,
            PipelineConcurrency concurrency,
            List<SavePipelineTemplateStage> stages)
            implements TemplateOptions {}

    public record InstantiatePipelineTemplate(
            String name,
            String description,
            Boolean enabled,
            List<ResourceBindingPayload> resourceBindings,
            Map<String, Object> parameterValues) {}

    public record ResourceBindingPayload(
            String placeholder,
            com.lightningpom.core.pipeline.PipelineTemplatePortability.ResourceType resourceType,
            String resourceId) {}

    public record SaveDefinitionTemplate(String name, String description) {}

    public record PipelineDefinitionReference(UUID id) {}

    public record PipelineTemplateReference(UUID id) {}

    public record PipelineTemplateSummaryView(
            UUID id,
            String name,
            String description,
            long templateVersion,
            int formatVersion,
            int maxParallelStages,
            long updatedAtEpochMillis,
            boolean shared) {}

    public record PipelineTemplateView(
            UUID id,
            String name,
            String description,
            long templateVersion,
            int formatVersion,
            int maxParallelStages,
            int maxParallelInstances,
            PipelineFailurePolicy defaultFailurePolicy,
            int runTimeoutSeconds,
            List<PipelineParameterPayload> parameters,
            PipelineConcurrency concurrency,
            List<PipelineTemplateStageView> stages,
            long createdAtEpochMillis,
            long updatedAtEpochMillis) {}

    public record PipelineTemplateStageView(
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

        // CPD-OFF: the template and definition API views intentionally expose the same stage fields.
        public static PipelineTemplateStageView from(PipelineStageViewSource stage) {
            return new PipelineTemplateStageView(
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
                    stage.orchestration().join(),
                    stage.orchestration().retry(),
                    stage.orchestration().matrix(),
                    stage.orchestration().repeat(),
                    stage.orchestration().pipeline(),
                    stage.orchestration().outputs(),
                    stage.orchestration().concurrencyKey(),
                    stage.orchestration().approval());
        }
        // CPD-ON
    }
}

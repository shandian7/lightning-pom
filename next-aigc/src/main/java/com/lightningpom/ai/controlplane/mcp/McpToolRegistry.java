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
package com.lightningpom.ai.controlplane.mcp;

import com.lightningpom.ai.client.McpAssetClient;
import com.lightningpom.ai.client.McpMetricsClient;
import com.lightningpom.ai.client.McpPipelineCatalogClient;
import com.lightningpom.ai.client.McpPipelineRunClient;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.failure.Failures;
import com.lightningpom.core.observation.MetricStep;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.ListAssetsUseCase;
import com.lightningpom.core.usecase.ListDockerContainersUseCase;
import com.lightningpom.core.usecase.ReadAuditChainUseCase;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The P0 read-only tools. Every entry goes through an existing use case; none receives a store, which is what
 * keeps RBAC, row scope and the audit chain the same as the console's reads.
 *
 * <p>The tools that speak for another service reach it through a port rather than through its use cases: the
 * asset, script and service reads belong to the asset-operations service, the pipeline reads to the
 * pipeline-build service, and the metric history to the observability service. The tools whose use cases
 * live in the shared kernel are called directly.
 */
public final class McpToolRegistry {

    public static final String ACTION = "mcp.call";

    private final List<McpProtocol.Tool> tools = new ArrayList<>();
    private final Map<String, Handler> handlers = new LinkedHashMap<>();
    private final AuditRecorder audit;
    private final Clock clock;

    public McpToolRegistry(
            ListAssetsUseCase assets,
            McpAssetClient asset,
            McpPipelineCatalogClient pipelines,
            McpPipelineRunClient pipelineView,
            ListDockerContainersUseCase containers,
            McpMetricsClient metrics,
            ReadAuditChainUseCase auditChain,
            AuditRecorder audit,
            Clock clock) {
        this.audit = audit;
        this.clock = clock;
        register(
                "list_assets",
                "List assets in the caller's tenant",
                schema(
                        Map.of(
                                "current",
                                integer("one-based page number"),
                                "size",
                                integer("page size"),
                                "q",
                                string("optional name fragment to search")),
                        List.of()),
                args -> assets.page(caller(args), query(args, "q"), page(args)));
        register(
                "get_asset_detail",
                "Read one asset by id",
                schema(Map.of("assetId", string("asset UUID")), List.of("assetId")),
                args -> asset.getAsset(caller(args), uuid(args, "assetId")));
        register(
                "list_scripts",
                "List scripts in the caller's tenant",
                schema(
                        Map.of(
                                "current",
                                integer("one-based page number"),
                                "size",
                                integer("page size"),
                                "q",
                                string("optional name fragment to search")),
                        List.of()),
                args -> asset.listScripts(caller(args), query(args, "q"), page(args)));
        register(
                "get_script",
                "Read one script by id",
                schema(Map.of("scriptId", string("script UUID")), List.of("scriptId")),
                args -> asset.getScript(caller(args), uuid(args, "scriptId")));
        if (pipelines != null) {
            register(
                    "list_pipelines",
                    "List pipeline definitions",
                    schema(
                            Map.of("current", integer("one-based page number"), "size", integer("page size")),
                            List.of()),
                    args -> pipelines.listPipelines(caller(args), tenant(args), page(args)));
        }
        if (pipelineView != null) {
            register(
                    "get_pipeline_run",
                    "Read one pipeline run",
                    schema(Map.of("runId", string("run UUID")), List.of("runId")),
                    args -> pipelineView.viewRun(caller(args), tenant(args), uuid(args, "runId")));
        }
        if (pipelineView != null) {
            register(
                    "tail_stage_log",
                    "Tail one pipeline stage's log",
                    schema(
                            Map.of(
                                    "runId", string("run UUID"),
                                    "stageRunId", string("stage run UUID"),
                                    "limit", integer("maximum log lines")),
                            List.of("runId", "stageRunId")),
                    args -> pipelineView.tailStageLog(
                            caller(args),
                            tenant(args),
                            uuid(args, "runId"),
                            uuid(args, "stageRunId"),
                            0,
                            positive(args, "limit", 100)));
        }
        register(
                "tail_service_log",
                "Tail one service's log",
                schema(
                        Map.of("serviceId", string("service UUID"), "tailLines", integer("maximum log lines")),
                        List.of("serviceId")),
                args -> asset.readServiceLogs(
                        caller(args), tenant(args), uuid(args, "serviceId"), positive(args, "tailLines", 100)));
        register(
                "list_services",
                "List service definitions",
                schema(Map.of("current", integer("one-based page number"), "size", integer("page size")), List.of()),
                args -> asset.listServices(caller(args), tenant(args), page(args)));
        register(
                "docker_list",
                "List containers on one agent",
                schema(Map.of("agentId", string("agent UUID")), List.of("agentId")),
                args -> containers.list(caller(args), tenant(args), new AgentId(uuid(args, "agentId"))));
        register(
                "node_metrics",
                "Read an agent's metric history",
                schema(
                        Map.of(
                                "agentId", string("agent UUID"),
                                "from", string("ISO-8601 start"),
                                "to", string("ISO-8601 end"),
                                "step", string("raw or 5m")),
                        List.of("agentId", "from", "to")),
                args -> metrics.readHistory(
                        caller(args),
                        tenant(args),
                        new AgentId(uuid(args, "agentId")),
                        Instant.parse(str(args, "from")),
                        Instant.parse(str(args, "to")),
                        step(args),
                        clock.instant()));
        register(
                "query_audit",
                "Read the tenant's audit chain",
                schema(
                        Map.of("afterSeq", integer("sequence to read after"), "limit", integer("maximum entries")),
                        List.of()),
                args -> auditChain.read(
                        caller(args), tenant(args), nonNegative(args, "afterSeq", 0), positive(args, "limit", 50)));
    }

    public List<McpProtocol.Tool> tools() {
        return List.copyOf(tools);
    }

    public McpProtocol.CallResult call(String name, Principal caller, String actor, Map<String, Object> arguments) {
        Handler handler = handlers.get(name);
        if (handler == null) {
            return McpProtocol.CallResult.failed("unknown tool " + name);
        }
        Map<String, Object> args = arguments == null ? Map.of() : arguments;
        long started = System.nanoTime();
        try {
            Object value = handler.apply(new Context(caller, actor, args));
            record(name, actor, caller.tenant(), "OK", started);
            return McpProtocol.CallResult.ok(McpJson.write(value));
        } catch (Exception failure) {
            record(name, actor, caller.tenant(), "FAILED", started);
            if (failure instanceof RuntimeException runtime) {
                return Failures.rethrow(runtime);
            }
            throw new IllegalStateException(failure);
        }
    }

    private void record(String name, String actor, TenantId tenant, String status, long started) {
        audit.append(AuditEvent.of(
                tenant,
                actor,
                ACTION,
                AuditTargets.TENANT,
                AuditDetails.of("tool", name, "status", status, "millis", (System.nanoTime() - started) / 1_000_000),
                clock.instant()));
    }

    private void register(String name, String description, Map<String, Object> schema, Handler handler) {
        tools.add(new McpProtocol.Tool(name, description, schema));
        handlers.put(name, handler);
    }

    private interface Handler {
        Object apply(Context context);
    }

    private record Context(Principal caller, String actor, Map<String, Object> args) {}

    private static Principal caller(Context context) {
        return context.caller();
    }

    private static TenantId tenant(Context context) {
        return context.caller().tenant();
    }

    private static Map<String, Object> schema(Map<String, Object> properties, List<String> required) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", "object");
        out.put("properties", properties);
        out.put("required", required);
        out.put("additionalProperties", false);
        return out;
    }

    private static Map<String, Object> string(String description) {
        return Map.of("type", "string", "description", description);
    }

    private static Map<String, Object> integer(String description) {
        return Map.of("type", "integer", "description", description);
    }

    private static PageRequest page(Context context) {
        return PageRequest.of(number(context.args(), "current", 1), number(context.args(), "size", 20));
    }

    /** An optional search fragment: absent or blank means the unfiltered page. */
    private static String query(Context context, String key) {
        Object value = context.args().get(key);
        if (!(value instanceof String text) || text.isBlank()) {
            return null;
        }
        return text.trim();
    }

    private static String str(Context context, String key) {
        Object value = context.args().get(key);
        if (!(value instanceof String text) || text.isBlank()) {
            throw new IllegalArgumentException(key + " is required");
        }
        return text;
    }

    private static UUID uuid(Context context, String key) {
        return UUID.fromString(str(context, key));
    }

    private static int number(Map<String, Object> args, String key, int fallback) {
        Object value = args.get(key);
        if (value == null) {
            return fallback;
        }
        if (!(value instanceof Number number)) {
            throw new IllegalArgumentException(key + " must be a number");
        }
        return number.intValue();
    }

    private static int positive(Context context, String key, int fallback) {
        int value = number(context.args(), key, fallback);
        if (value < 1 || value > 1000) {
            throw new IllegalArgumentException(key + " must be between 1 and 1000");
        }
        return value;
    }

    private static long nonNegative(Context context, String key, long fallback) {
        Object value = context.args().get(key);
        if (value == null) {
            return fallback;
        }
        if (!(value instanceof Number number) || number.longValue() < 0) {
            throw new IllegalArgumentException(key + " must be a non-negative number");
        }
        return number.longValue();
    }

    private static MetricStep step(Context context) {
        String value = context.args().get("step") == null ? "raw" : str(context, "step");
        return switch (value) {
            case "raw" -> MetricStep.RAW;
            case "5m" -> MetricStep.FIVE_MINUTES;
            default -> throw new IllegalArgumentException("step must be raw or 5m");
        };
    }
}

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
import com.lightningpom.ai.client.McpPipelineBuildClient;
import com.lightningpom.ai.client.McpPipelineRunClient;
import com.lightningpom.ai.client.ReleaseTarget;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.command.CommandSpecFactory;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.failure.Failures;
import com.lightningpom.core.mcp.McpConfirmationStore;
import com.lightningpom.core.port.DockerExec;
import com.lightningpom.core.port.DockerExecListener;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.usecase.ChangeContainerStateUseCase;
import com.lightningpom.core.usecase.DispatchCommandUseCase;
import com.lightningpom.core.usecase.OpenDockerExecUseCase;
import com.lightningpom.core.usecase.WriteAgentFileUseCase;
import com.lightningpom.protocol.DockerExecStream;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * Controlled writes and destructive tools. Every entry requires {@code confirm=true} plus a short-lived
 * confirmation token minted by the preview call; the tool then delegates to the same use case the console uses,
 * so command shadow/enforce, row scope and the domain audit all stay in force.
 */
public final class McpWriteToolRegistry {

    private static final int CONFIRM_TTL_SECONDS = 120;

    /** A tool's wait budget is bounded both ways: a negative wait is meaningless and a huge one pins an agent. */
    private static final int MIN_WAIT_MILLIS = 1_000;

    private static final int MAX_WAIT_MILLIS = 60_000;

    private final List<McpProtocol.Tool> tools = new ArrayList<>();
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final OpenDockerExecUseCase dockerExecUseCase;
    private final CredentialKeyring keyring;
    private final McpConfirmationStore confirmations;
    private final AuditRecorder audit;
    private final Clock clock;

    public McpWriteToolRegistry(
            DispatchCommandUseCase dispatch,
            WriteAgentFileUseCase files,
            McpPipelineRunClient pipelines,
            McpPipelineBuildClient builds,
            ChangeContainerStateUseCase containers,
            OpenDockerExecUseCase dockerExec,
            McpAssetClient services,
            CredentialKeyring keyring,
            McpConfirmationStore confirmations,
            AuditRecorder audit,
            Clock clock) {
        this.dockerExecUseCase = dockerExec;
        this.keyring = keyring;
        this.confirmations = confirmations;
        this.audit = audit;
        this.clock = clock;
        register(
                "dispatch_command",
                "Dispatch one argv command to an agent",
                Action.DISPATCH_COMMAND,
                false,
                McpToolSchemas.schema(McpToolSchemas.commandProperties(), List.of("agentId", "argv", "confirm")),
                args -> dispatch.dispatch(
                        args.caller(),
                        args.tenant(),
                        new AgentId(args.uuid("agentId")),
                        CommandSpecFactory.build(
                                        args.caller(),
                                        args.strings("argv"),
                                        args.optional("rootId"),
                                        args.optional("relativePath"),
                                        args.stringMap("environment"),
                                        List.of(),
                                        args.boundedNumber("timeoutMillis", 60_000, MIN_WAIT_MILLIS, MAX_WAIT_MILLIS),
                                        args.tenant())
                                .spec(),
                        args.now()));
        register(
                "write_file",
                "Write UTF-8 text under a registered agent root",
                Action.MANAGE_FILES,
                false,
                McpToolSchemas.schema(
                        Map.of(
                                "agentId", McpToolSchemas.string("agent UUID"),
                                "rootId", McpToolSchemas.string("registered root id"),
                                "path", McpToolSchemas.string("relative path"),
                                "content", McpToolSchemas.string("UTF-8 content"),
                                "confirm", McpToolSchemas.bool("must be true to execute")),
                        List.of("agentId", "rootId", "path", "content", "confirm")),
                args -> Map.of(
                        "backupPath",
                        files.writeText(
                                args.caller(),
                                args.tenant(),
                                new AgentId(args.uuid("agentId")),
                                args.string("rootId"),
                                args.string("path"),
                                args.string("content"),
                                args.now())));
        if (pipelines != null) {
            register(
                    "run_pipeline",
                    "Start one pipeline definition",
                    Action.RUN_PIPELINES,
                    false,
                    McpToolSchemas.schema(
                            Map.of(
                                    "definitionId", McpToolSchemas.string("pipeline definition UUID"),
                                    "confirm", McpToolSchemas.bool("must be true to execute")),
                            List.of("definitionId", "confirm")),
                    args -> pipelines.startRun(
                            args.caller(),
                            args.tenant(),
                            args.uuid("definitionId"),
                            new LinkedHashMap<String, Object>(args.stringMap("parameters")),
                            args.number("priority", 5),
                            args.optional("idempotencyKey"),
                            args.now()));
            register(
                    "cancel_pipeline",
                    "Cancel one running pipeline",
                    Action.CANCEL_PIPELINES,
                    false,
                    McpToolSchemas.schema(
                            Map.of(
                                    "runId",
                                    McpToolSchemas.string("pipeline run UUID"),
                                    "confirm",
                                    McpToolSchemas.bool("must be true to execute")),
                            List.of("runId", "confirm")),
                    args -> pipelines.cancelRun(args.caller(), args.tenant(), args.uuid("runId"), args.now()));
        }
        register(
                "start_build",
                "Start one build configuration",
                Action.MANAGE_BUILDS,
                false,
                McpToolSchemas.schema(
                        Map.of(
                                "configId", McpToolSchemas.string("build configuration UUID"),
                                "requestedRunnerId", McpToolSchemas.string("optional runner id"),
                                "confirm", McpToolSchemas.bool("must be true to execute")),
                        List.of("configId", "confirm")),
                args -> builds.startBuildRun(
                        args.caller(),
                        args.tenant(),
                        args.uuid("configId"),
                        args.optional("requestedRunnerId"),
                        args.now()));
        register(
                "docker_exec",
                "Run one argv command inside a container",
                Action.MANAGE_DOCKER,
                true,
                McpToolSchemas.schema(
                        Map.of(
                                "agentId", McpToolSchemas.string("agent UUID"),
                                "containerId", McpToolSchemas.string("container id"),
                                "argv", McpToolSchemas.array("argv, never a shell string"),
                                "user", McpToolSchemas.string("optional container user"),
                                "timeoutMillis", McpToolSchemas.integer("wait budget"),
                                "confirm", McpToolSchemas.bool("must be true to execute")),
                        List.of("agentId", "containerId", "argv", "confirm")),
                this::dockerExec);
        register(
                "service_action",
                "Start, stop, restart or remove a service",
                Action.MANAGE_SERVICES,
                true,
                McpToolSchemas.schema(
                        Map.of(
                                "serviceId", McpToolSchemas.string("service UUID"),
                                "action", McpToolSchemas.string("START, STOP, RESTART or REMOVE"),
                                "confirmName", McpToolSchemas.string("service name, required for REMOVE"),
                                "confirm", McpToolSchemas.bool("must be true to execute")),
                        List.of("serviceId", "action", "confirm")),
                args -> serviceAction(args, services));
        register(
                "release_publish",
                "Publish a succeeded build run to one agent path",
                Action.MANAGE_BUILDS,
                true,
                McpToolSchemas.schema(
                        Map.of(
                                "configId", McpToolSchemas.string("build configuration UUID"),
                                "runId", McpToolSchemas.string("build run UUID"),
                                "targetAgentId", McpToolSchemas.string("target agent UUID"),
                                "rootId", McpToolSchemas.string("registered root id"),
                                "targetPath", McpToolSchemas.string("path under the root"),
                                "replaceExisting", McpToolSchemas.bool("replace an existing file"),
                                "confirm", McpToolSchemas.bool("must be true to execute")),
                        List.of("configId", "runId", "targetAgentId", "rootId", "targetPath", "confirm")),
                args -> builds.startBuildRelease(
                        args.caller(),
                        args.tenant(),
                        args.uuid("configId"),
                        args.uuid("runId"),
                        List.of(new ReleaseTarget(
                                args.uuid("targetAgentId"), args.string("rootId"),
                                args.string("targetPath"), args.bool("replaceExisting", false))),
                        args.now()));
    }

    public List<McpProtocol.Tool> tools() {
        return List.copyOf(tools);
    }

    public boolean has(String name) {
        return entries.containsKey(name);
    }

    public McpProtocol.CallResult call(String name, Principal caller, String clientId, Map<String, Object> arguments) {
        Entry entry = entries.get(name);
        if (entry == null) {
            return McpProtocol.CallResult.failed("unknown tool " + name);
        }
        Map<String, Object> args = arguments == null ? Map.of() : arguments;
        RoleBasedAuthorizer.require(caller, entry.action(), caller.tenant());
        Instant now = clock.instant();
        try {
            if (!Boolean.TRUE.equals(args.get("confirm"))) {
                Instant expiresAt = now.plusSeconds(CONFIRM_TTL_SECONDS);
                McpConfirmation.Issued issued =
                        McpConfirmation.issue(keyring, caller.tenant(), clientId, name, args, expiresAt);
                if (!confirmations.remember(issued.tokenId(), expiresAt, now)) {
                    throw new IllegalStateException("a confirmation token could not be recorded");
                }
                Map<String, Object> preview = new LinkedHashMap<>();
                preview.put("confirmationRequired", true);
                preview.put("confirmationToken", issued.token());
                preview.put("expiresAtEpochMillis", expiresAt.toEpochMilli());
                preview.put("summary", entry.summary().apply(new McpToolArgs(caller, clientId, args, now)));
                McpWriteAudit.record(audit, clock, name, caller.tenant(), clientId, entry.destructive(), "PREVIEW");
                return McpProtocol.CallResult.ok(McpJson.write(preview));
            }
            String tokenId = McpConfirmation.verify(
                    keyring,
                    args.get("confirmationToken") instanceof String token ? token : null,
                    caller.tenant(),
                    clientId,
                    name,
                    args,
                    now);
            // Signature first, then the spend: a token that verifies twice must still execute once, and the
            // conditional delete is what makes two racing confirmations serialize on the row.
            if (!confirmations.consume(tokenId, now)) {
                throw new IllegalArgumentException("a confirmation token was already used");
            }
            Object value = entry.executor().apply(new McpToolArgs(caller, clientId, args, now));
            McpWriteAudit.record(audit, clock, name, caller.tenant(), clientId, entry.destructive(), "OK");
            return McpProtocol.CallResult.ok(McpJson.write(value));
        } catch (Exception failure) {
            McpWriteAudit.record(audit, clock, name, caller.tenant(), clientId, entry.destructive(), "FAILED");
            if (failure instanceof RuntimeException runtime) {
                return Failures.rethrow(runtime);
            }
            throw new IllegalStateException(failure);
        }
    }

    private Map<String, Object> dockerExec(McpToolArgs args) {
        String containerId = args.string("containerId");
        List<String> command = args.strings("argv");
        String user = args.optional("user");
        long timeout = args.boundedNumber("timeoutMillis", 5_000, MIN_WAIT_MILLIS, MAX_WAIT_MILLIS);
        BoundedOutput output = new BoundedOutput();
        CountDownLatch done = new CountDownLatch(1);
        int[] exit = {-1};
        String[] failure = {null};
        DockerExec exec = null;
        try {
            exec = dockerExecUseCase.open(
                    args.caller(),
                    args.tenant(),
                    new AgentId(args.uuid("agentId")),
                    containerId,
                    command,
                    user,
                    new DockerExecListener() {
                        @Override
                        public void output(DockerExecStream stream, String text) {
                            output.append(text);
                        }

                        @Override
                        public void exit(int code) {
                            exit[0] = code;
                            done.countDown();
                        }

                        @Override
                        public void failed(String reason) {
                            failure[0] = reason;
                            done.countDown();
                        }
                    },
                    args.now());
            boolean finished = done.await(timeout, TimeUnit.MILLISECONDS);
            if (!finished) {
                exec.close();
            }
            String text = output.snapshot();
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("containerId", containerId);
            result.put("exitCode", exit[0]);
            result.put("timedOut", !finished);
            result.put("failed", failure[0] == null ? "" : failure[0]);
            result.put("output", text);
            return result;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("the container exec was interrupted", interrupted);
        } finally {
            if (exec != null) {
                exec.close();
            }
        }
    }

    private Map<String, Object> serviceAction(McpToolArgs args, McpAssetClient services) {
        UUID id = args.uuid("serviceId");
        String action = args.string("action").toUpperCase(Locale.ROOT);
        switch (action) {
            case "START" -> services.startService(args.caller(), args.tenant(), id, args.now());
            case "STOP" -> services.stopService(args.caller(), args.tenant(), id, args.now());
            case "RESTART" -> services.restartService(args.caller(), args.tenant(), id, args.now());
            case "REMOVE" ->
                services.deleteService(args.caller(), args.tenant(), id, args.string("confirmName"), args.now());
            default -> throw new IllegalArgumentException("action must be START, STOP, RESTART or REMOVE");
        }
        return Map.of("serviceId", id.toString(), "action", action);
    }

    private void register(
            String name,
            String description,
            Action action,
            boolean destructive,
            Map<String, Object> schema,
            Function<McpToolArgs, Object> executor) {
        tools.add(new McpProtocol.Tool(name, description, schema));
        entries.put(name, new Entry(action, destructive, executor, preview(name)));
    }

    private static Function<McpToolArgs, Object> preview(String tool) {
        return args -> Map.of("tool", tool, "arguments", args.preview());
    }

    private record Entry(
            Action action,
            boolean destructive,
            Function<McpToolArgs, Object> executor,
            Function<McpToolArgs, Object> summary) {}

    /** Bounded transcript shared by the exec listener and the caller; owns its own private lock. */
    private static final class BoundedOutput {
        private static final int LIMIT = 64_000;
        private final Object lock = new Object();
        private final StringBuilder text = new StringBuilder();

        void append(String chunk) {
            synchronized (lock) {
                if (text.length() < LIMIT) {
                    text.append(chunk, 0, Math.min(chunk.length(), LIMIT - text.length()));
                }
            }
        }

        String snapshot() {
            synchronized (lock) {
                return text.toString();
            }
        }
    }
}

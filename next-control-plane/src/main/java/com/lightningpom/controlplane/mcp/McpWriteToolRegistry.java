package com.lightningpom.controlplane.mcp;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.command.CommandSpecFactory;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.mcp.McpConfirmationStore;
import com.lightningpom.core.port.DockerExec;
import com.lightningpom.core.port.DockerExecListener;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.usecase.ChangeContainerStateUseCase;
import com.lightningpom.core.usecase.DeleteServiceUseCase;
import com.lightningpom.core.usecase.DispatchCommandUseCase;
import com.lightningpom.core.usecase.OpenDockerExecUseCase;
import com.lightningpom.core.usecase.RestartServiceUseCase;
import com.lightningpom.core.usecase.RunPipelineUseCase;
import com.lightningpom.core.usecase.StartBuildReleaseUseCase;
import com.lightningpom.core.usecase.StartBuildRunUseCase;
import com.lightningpom.core.usecase.StartServiceUseCase;
import com.lightningpom.core.usecase.StopServiceUseCase;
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
            RunPipelineUseCase pipelines,
            StartBuildRunUseCase builds,
            ChangeContainerStateUseCase containers,
            OpenDockerExecUseCase dockerExec,
            StartServiceUseCase startService,
            StopServiceUseCase stopService,
            RestartServiceUseCase restartService,
            DeleteServiceUseCase deleteService,
            StartBuildReleaseUseCase releases,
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
                schema(commandProperties(), List.of("agentId", "argv", "confirm")),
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
                schema(
                        Map.of(
                                "agentId", string("agent UUID"),
                                "rootId", string("registered root id"),
                                "path", string("relative path"),
                                "content", string("UTF-8 content"),
                                "confirm", bool("must be true to execute")),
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
                    schema(
                            Map.of(
                                    "definitionId", string("pipeline definition UUID"),
                                    "confirm", bool("must be true to execute")),
                            List.of("definitionId", "confirm")),
                    args -> pipelines.start(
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
                    schema(
                            Map.of("runId", string("pipeline run UUID"), "confirm", bool("must be true to execute")),
                            List.of("runId", "confirm")),
                    args -> pipelines.cancel(args.caller(), args.tenant(), args.uuid("runId"), args.now()));
        }
        register(
                "start_build",
                "Start one build configuration",
                Action.MANAGE_BUILDS,
                false,
                schema(
                        Map.of(
                                "configId", string("build configuration UUID"),
                                "requestedRunnerId", string("optional runner id"),
                                "confirm", bool("must be true to execute")),
                        List.of("configId", "confirm")),
                args -> builds.start(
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
                schema(
                        Map.of(
                                "agentId", string("agent UUID"),
                                "containerId", string("container id"),
                                "argv", array("argv, never a shell string"),
                                "user", string("optional container user"),
                                "timeoutMillis", integer("wait budget"),
                                "confirm", bool("must be true to execute")),
                        List.of("agentId", "containerId", "argv", "confirm")),
                this::dockerExec);
        register(
                "service_action",
                "Start, stop, restart or remove a service",
                Action.MANAGE_SERVICES,
                true,
                schema(
                        Map.of(
                                "serviceId", string("service UUID"),
                                "action", string("START, STOP, RESTART or REMOVE"),
                                "confirmName", string("service name, required for REMOVE"),
                                "confirm", bool("must be true to execute")),
                        List.of("serviceId", "action", "confirm")),
                args -> serviceAction(args, startService, stopService, restartService, deleteService));
        register(
                "release_publish",
                "Publish a succeeded build run to one agent path",
                Action.MANAGE_BUILDS,
                true,
                schema(
                        Map.of(
                                "configId", string("build configuration UUID"),
                                "runId", string("build run UUID"),
                                "targetAgentId", string("target agent UUID"),
                                "rootId", string("registered root id"),
                                "targetPath", string("path under the root"),
                                "replaceExisting", bool("replace an existing file"),
                                "confirm", bool("must be true to execute")),
                        List.of("configId", "runId", "targetAgentId", "rootId", "targetPath", "confirm")),
                args -> releases.start(
                        args.caller(),
                        args.tenant(),
                        args.uuid("configId"),
                        args.uuid("runId"),
                        new StartBuildReleaseUseCase.Request(
                                List.of(new StartBuildReleaseUseCase.Target(
                                        args.uuid("targetAgentId"), args.string("rootId"),
                                        args.string("targetPath"), args.bool("replaceExisting", false))),
                                null,
                                null),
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
                preview.put("summary", entry.summary().apply(new Args(caller, clientId, args, now)));
                record(name, caller.tenant(), clientId, entry.destructive(), "PREVIEW");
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
            Object value = entry.executor().apply(new Args(caller, clientId, args, now));
            record(name, caller.tenant(), clientId, entry.destructive(), "OK");
            return McpProtocol.CallResult.ok(McpJson.write(value));
        } catch (Exception failure) {
            record(name, caller.tenant(), clientId, entry.destructive(), "FAILED");
            if (failure instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IllegalStateException(failure);
        }
    }

    private Map<String, Object> dockerExec(Args args) {
        String containerId = args.string("containerId");
        List<String> command = args.strings("argv");
        String user = args.optional("user");
        long timeout = args.boundedNumber("timeoutMillis", 5_000, MIN_WAIT_MILLIS, MAX_WAIT_MILLIS);
        StringBuilder output = new StringBuilder();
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
                            synchronized (output) {
                                if (output.length() < 64_000) {
                                    output.append(text, 0, Math.min(text.length(), 64_000 - output.length()));
                                }
                            }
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
            String text;
            synchronized (output) {
                text = output.toString();
            }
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

    private Map<String, Object> serviceAction(
            Args args,
            StartServiceUseCase start,
            StopServiceUseCase stop,
            RestartServiceUseCase restart,
            DeleteServiceUseCase delete) {
        UUID id = args.uuid("serviceId");
        String action = args.string("action").toUpperCase(Locale.ROOT);
        switch (action) {
            case "START" -> start.start(args.caller(), args.tenant(), id, args.now());
            case "STOP" -> stop.stop(args.caller(), args.tenant(), id, args.now());
            case "RESTART" -> restart.restart(args.caller(), args.tenant(), id, args.now());
            case "REMOVE" -> delete.delete(args.caller(), args.tenant(), id, args.string("confirmName"), args.now());
            default -> throw new IllegalArgumentException("action must be START, STOP, RESTART or REMOVE");
        }
        return Map.of("serviceId", id.toString(), "action", action);
    }

    private void record(String tool, TenantId tenant, String clientId, boolean destructive, String status) {
        audit.append(AuditEvent.of(
                tenant,
                "mcp:" + clientId,
                McpToolRegistry.ACTION,
                AuditTargets.TENANT,
                AuditDetails.of("tool", tool, "status", status, "kind", destructive ? "destructive" : "write"),
                clock.instant()));
    }

    private void register(
            String name,
            String description,
            Action action,
            boolean destructive,
            Map<String, Object> schema,
            Function<Args, Object> executor) {
        tools.add(new McpProtocol.Tool(name, description, schema));
        entries.put(name, new Entry(action, destructive, executor, preview(name)));
    }

    private static Function<Args, Object> preview(String tool) {
        return args -> Map.of("tool", tool, "arguments", args.preview());
    }

    private record Entry(
            Action action, boolean destructive, Function<Args, Object> executor, Function<Args, Object> summary) {}

    private record Args(Principal caller, String clientId, Map<String, Object> values, Instant now) {

        /** How much of a written file the preview shows; the count carries the size, this carries the shape. */
        private static final int CONTENT_PREVIEW_CHARS = 200;

        TenantId tenant() {
            return caller.tenant();
        }

        String string(String key) {
            Object value = values.get(key);
            if (!(value instanceof String text) || text.isBlank()) {
                throw new IllegalArgumentException(key + " is required");
            }
            return text;
        }

        String optional(String key) {
            Object value = values.get(key);
            return value instanceof String text && !text.isBlank() ? text : null;
        }

        UUID uuid(String key) {
            return UUID.fromString(string(key));
        }

        boolean bool(String key, boolean fallback) {
            Object value = values.get(key);
            return value instanceof Boolean flag ? flag : fallback;
        }

        int number(String key, int fallback) {
            Object value = values.get(key);
            if (value == null) {
                return fallback;
            }
            if (!(value instanceof Number number)) {
                throw new IllegalArgumentException(key + " must be a number");
            }
            return number.intValue();
        }

        /** A wait budget clamped to the range the agent can honour, rather than passed through as given. */
        int boundedNumber(String key, int fallback, int min, int max) {
            return Math.max(min, Math.min(number(key, fallback), max));
        }

        List<String> strings(String key) {
            Object value = values.get(key);
            if (!(value instanceof List<?> list) || list.isEmpty()) {
                throw new IllegalArgumentException(key + " must be a non-empty array of strings");
            }
            List<String> out = new ArrayList<>();
            for (Object item : list) {
                if (!(item instanceof String text)) {
                    throw new IllegalArgumentException(key + " must contain only strings");
                }
                out.add(text);
            }
            return out;
        }

        @SuppressWarnings("unchecked")
        Map<String, String> stringMap(String key) {
            Object value = values.get(key);
            if (!(value instanceof Map<?, ?> map)) {
                return Map.of();
            }
            Map<String, String> out = new LinkedHashMap<>();
            map.forEach((k, v) -> {
                if (k instanceof String name && v instanceof String text) {
                    out.put(name, text);
                }
            });
            return out;
        }

        /**
         * What the human confirming the call is shown. The command and the shape of the write are the facts a
         * confirmation is about: {@code argv} is the command that will run, and {@code content} is how much
         * will be written and how it begins - truncated, because the point is recognisability, not a second
         * copy of the payload. Values of {@code environment} stay masked: a name there can be recognised from
         * the other fields, while a value is exactly what the platform's secret rule exists to keep out of a
         * reader's hands.
         */
        Map<String, Object> preview() {
            Map<String, Object> out = new LinkedHashMap<>();
            values.forEach((key, value) -> {
                if (key.equals("environment") || key.equals("confirmationToken")) {
                    out.put(key, "***");
                } else if (key.equals("content") && value instanceof String text) {
                    out.put("contentChars", text.length());
                    out.put(
                            "contentPreview",
                            text.length() <= CONTENT_PREVIEW_CHARS
                                    ? text
                                    : text.substring(0, CONTENT_PREVIEW_CHARS) + "…");
                } else if (value instanceof List<?> list) {
                    out.put(key, key.equals("argv") ? list : list.size() + " item(s)");
                } else {
                    out.put(key, value);
                }
            });
            return out;
        }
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

    private static Map<String, Object> bool(String description) {
        return Map.of("type", "boolean", "description", description);
    }

    private static Map<String, Object> array(String description) {
        return Map.of("type", "array", "items", Map.of("type", "string"), "description", description);
    }

    private static Map<String, Object> commandProperties() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("agentId", string("agent UUID"));
        out.put("argv", array("argv, never a shell string"));
        out.put("rootId", string("optional registered root id"));
        out.put("relativePath", string("optional path under the root"));
        out.put(
                "environment",
                Map.of("type", "object", "description", "environment overlay; dropped without the grant"));
        out.put("timeoutMillis", integer("command budget"));
        out.put("confirm", bool("must be true to execute"));
        return out;
    }
}

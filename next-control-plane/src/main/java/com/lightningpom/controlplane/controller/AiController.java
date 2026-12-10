package com.lightningpom.controlplane.controller;

import com.lightningpom.controlplane.ai.AiCatalogService;
import com.lightningpom.controlplane.ai.AiChatMessage;
import com.lightningpom.controlplane.ai.AiService;
import com.lightningpom.controlplane.ai.AiToolChatService;
import com.lightningpom.controlplane.ai.AiToolLoop;
import com.lightningpom.controlplane.ai.ChatRunContext;
import com.lightningpom.controlplane.ai.ChatTool;
import com.lightningpom.controlplane.kb.KbChatTool;
import com.lightningpom.controlplane.kb.KbRagService;
import com.lightningpom.controlplane.kb.KbService;
import com.lightningpom.controlplane.mcp.McpJson;
import com.lightningpom.core.ai.AiCatalogStore.Model;
import com.lightningpom.core.ai.AiCatalogStore.Provider;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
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
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** AI catalog administration, tenant credentials/preferences and the chat SSE boundary. */
@RestController
@RequestMapping("/api/v1/ai")
public class AiController {

    static final int MAX_PROMPT_CHARS = 8_000;
    static final int MAX_MESSAGES = 40;
    static final int MAX_TOTAL_CHARS = 32_000;

    /**
     * The chat stream's ceiling. An unbounded emitter was the bug: a client that vanished without the agent
     * noticing left the emitter and its upstream model call alive for as long as the model felt like talking,
     * and the console had no way to tell an open stream from a leaked one.
     */
    static final long SSE_TIMEOUT_MILLIS = 15 * 60_000L;

    private final AiService service;
    private final AiCatalogService catalog;
    private final AiToolChatService toolChat;
    private final KbService kbService;
    private final KbRagService kbRag;

    public AiController(AiService service, AiCatalogService catalog) {
        this(service, catalog, null, null, null);
    }

    public AiController(AiService service, AiCatalogService catalog, AiToolChatService toolChat) {
        this(service, catalog, toolChat, null, null);
    }

    @Autowired
    public AiController(
            AiService service,
            AiCatalogService catalog,
            AiToolChatService toolChat,
            KbService kbService,
            KbRagService kbRag) {
        this.service = service;
        this.catalog = catalog;
        this.toolChat = toolChat;
        this.kbService = kbService;
        this.kbRag = kbRag;
    }

    public record AiConfigView(
            String source,
            UUID modelId,
            UUID providerId,
            String providerName,
            String model,
            String displayName,
            String baseUrl,
            String apiKeyMasked,
            boolean tenantOverride,
            boolean legacyVariablesPresent,
            boolean chatAvailable,
            boolean embeddingAvailable) {}

    @GetMapping("/config")
    public AiConfigView config(@AuthenticationPrincipal Principal caller) {
        AiService.EffectiveConfig effective = service.effective(caller, null);
        boolean legacy = service.legacyVariablesPresent(caller);
        return new AiConfigView(
                effective == null ? "NONE" : effective.source(),
                effective == null ? null : effective.modelId(),
                effective == null ? null : effective.providerId(),
                effective == null ? null : effective.providerName(),
                effective == null ? null : effective.model(),
                effective == null ? null : effective.displayName(),
                effective == null ? null : effective.baseUrl(),
                effective == null ? "****" : mask(effective.apiKey()),
                effective != null && effective.tenantOverride(),
                legacy,
                service.chatAvailable(caller),
                service.embeddingAvailable(caller));
    }

    @GetMapping("/providers")
    public List<AiCatalogService.ProviderView> providers(@AuthenticationPrincipal Principal caller) {
        return catalog.providers(caller);
    }

    @PostMapping("/providers")
    @ResponseStatus(HttpStatus.CREATED)
    public AiCatalogService.ProviderView providerCreate(
            @AuthenticationPrincipal Principal caller, @RequestBody AiProviderBody body) {
        return catalog.providerView(caller, catalog.createProvider(caller, provider(body, null)));
    }

    @PutMapping("/providers/{id}")
    public AiCatalogService.ProviderView providerUpdate(
            @AuthenticationPrincipal Principal caller, @PathVariable String id, @RequestBody AiProviderBody body) {
        return catalog.providerView(caller, catalog.updateProvider(caller, uuid(id), provider(body, uuid(id))));
    }

    @DeleteMapping("/providers/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void providerDelete(@AuthenticationPrincipal Principal caller, @PathVariable String id) {
        catalog.deleteProvider(caller, uuid(id));
    }

    @PutMapping("/providers/sort")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void providerSort(@AuthenticationPrincipal Principal caller, @RequestBody AiSortBody body) {
        catalog.sortProviders(caller, ids(body));
    }

    @PutMapping("/providers/{id}/credential")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void credentialPut(
            @AuthenticationPrincipal Principal caller, @PathVariable String id, @RequestBody AiCredentialBody body) {
        catalog.putCredential(caller, uuid(id), body == null ? null : body.apiKey());
    }

    @DeleteMapping("/providers/{id}/credential")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void credentialDelete(@AuthenticationPrincipal Principal caller, @PathVariable String id) {
        catalog.deleteCredential(caller, uuid(id));
    }

    @PostMapping("/providers/{id}/check")
    public AiService.CheckResult providerCheck(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String id,
            @RequestBody(required = false) AiCredentialBody body) {
        return service.check(caller, uuid(id), body == null ? null : body.apiKey());
    }

    @GetMapping("/models")
    public List<AiCatalogService.ModelView> models(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(name = "providerId", required = false) String providerId,
            @RequestParam(name = "type", required = false) String type) {
        return catalog.models(caller, providerId == null || providerId.isBlank() ? null : uuid(providerId), type);
    }

    @PostMapping("/models")
    @ResponseStatus(HttpStatus.CREATED)
    public AiCatalogService.ModelView modelCreate(
            @AuthenticationPrincipal Principal caller, @RequestBody AiModelBody body) {
        return catalog.modelView(caller, catalog.createModel(caller, model(body)));
    }

    @PutMapping("/models/{id}")
    public AiCatalogService.ModelView modelUpdate(
            @AuthenticationPrincipal Principal caller, @PathVariable String id, @RequestBody AiModelBody body) {
        return catalog.modelView(caller, catalog.updateModel(caller, uuid(id), model(body)));
    }

    @DeleteMapping("/models/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void modelDelete(@AuthenticationPrincipal Principal caller, @PathVariable String id) {
        catalog.deleteModel(caller, uuid(id));
    }

    @PutMapping("/models/sort")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void modelSort(@AuthenticationPrincipal Principal caller, @RequestBody AiSortBody body) {
        if (body == null || body.providerId() == null || body.providerId().isBlank()) {
            throw new IllegalArgumentException("providerId is required when sorting models");
        }
        catalog.sortModels(caller, ids(body), uuid(body.providerId()));
    }

    @PutMapping("/models/{id}/preference")
    public AiCatalogService.ModelView preference(
            @AuthenticationPrincipal Principal caller, @PathVariable String id, @RequestBody AiPreferenceBody body) {
        if (body == null) {
            throw new IllegalArgumentException("a preference body is required");
        }
        return catalog.preference(caller, uuid(id), body.enabled(), body.isDefault(), body.paramsOverride());
    }

    @PostMapping(
            value = "/chat",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chat(@AuthenticationPrincipal Principal caller, @RequestBody AiChatRequest body) {
        List<AiChatMessage> messages = messages(body);
        // Authorized before the emitter exists. An SSE response has committed its 200 by the time the stream
        // runs, so a refusal raised inside it could only be an error event on a 200 - the one shape a browser
        // cannot tell apart from a working chat that said no. Checking here gives the same 403 the rest of
        // the API gives.
        service.requireChat(caller);
        String modelId = body == null ? null : body.modelId();
        boolean structured = body != null && Boolean.TRUE.equals(body.structured());
        List<UUID> mcpServerIds = body == null || body.mcpServerIds() == null
                ? List.of()
                : body.mcpServerIds().stream()
                        .filter(Objects::nonNull)
                        .distinct()
                        .toList();
        List<UUID> datasetIds = body == null || body.datasetIds() == null
                ? List.of()
                : body.datasetIds().stream().filter(Objects::nonNull).distinct().toList();
        boolean kbSearch = body != null && Boolean.TRUE.equals(body.kbSearch());
        if (!datasetIds.isEmpty() || kbSearch) {
            RoleBasedAuthorizer.require(caller, Action.USE_KB_SEARCH, caller.tenant());
        }
        List<AiChatMessage> chatMessages = messages;
        KbRagService.Injection injection = null;
        if (!datasetIds.isEmpty()) {
            if (kbRag == null || kbService == null) {
                throw new IllegalArgumentException("knowledge-base RAG is not configured");
            }
            injection = kbRag.inject(caller, datasetIds, messages);
            chatMessages = injection.messages();
        }
        List<ChatTool> builtins =
                kbSearch && kbService != null ? List.of(new KbChatTool(kbService, datasetIds)) : List.of();
        AiToolChatService.Prepared prepared = null;
        if (!mcpServerIds.isEmpty() || !builtins.isEmpty()) {
            if (toolChat == null) {
                throw new IllegalArgumentException("MCP tools are not configured on this deployment");
            }
            prepared = toolChat.prepare(caller, modelId, mcpServerIds, builtins, structured);
        }
        KbRagService.Injection selectedInjection = injection;
        List<AiChatMessage> selectedMessages = chatMessages;
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MILLIS);
        ChatRunContext toolRun =
                prepared == null ? null : new ChatRunContext(UUID.randomUUID().toString());
        emitter.onTimeout(() -> {
            if (toolRun != null) {
                toolRun.cancel();
            }
            emitter.complete();
        });
        if (toolRun != null) {
            emitter.onError(_ -> toolRun.cancel());
            emitter.onCompletion(() -> {
                if (!toolRun.finished()) {
                    toolRun.cancel();
                }
            });
        }
        AiToolChatService.Prepared selected = prepared;
        if (toolRun != null) {
            Thread heartbeat = Thread.ofVirtual().start(() -> {
                try {
                    while (!toolRun.finished() && !toolRun.cancelled()) {
                        Thread.sleep(15_000);
                        if (!toolRun.finished() && !toolRun.cancelled()) {
                            sendComment(emitter, "ping");
                        }
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } catch (StreamDisconnected _) {
                    toolRun.cancel();
                    emitter.complete();
                }
            });
            toolRun.registerCancellation(heartbeat::interrupt);
        }
        // Scoped values are not inherited by a new virtual thread. Carry the request's RBAC snapshot explicitly;
        // otherwise a platform administrator loses the platform bypass and custom roles fall back to static grants.
        var permissions = com.lightningpom.core.security.PermissionContext.current();
        Runnable stream = () -> {
            try {
                String doneData = "OK";
                if (selectedInjection != null) {
                    send(emitter, "kb_trace", McpJson.write(selectedInjection.trace()));
                    if (!selectedInjection.sources().isEmpty()) {
                        send(emitter, "kb_sources", McpJson.write(selectedInjection.sources()));
                    }
                }
                if (selected != null) {
                    send(emitter, "run_started", McpJson.write(Map.of("runId", toolRun.runId())));
                    AiToolLoop.Result result = toolChat.execute(
                            caller,
                            selected,
                            selectedMessages,
                            fragment -> send(emitter, "delta", fragment),
                            event -> send(
                                    emitter,
                                    "RUNNING".equals(event.status()) ? "tool_start" : "tool_result",
                                    McpJson.write(event)),
                            toolRun);
                    if (result.cancelled()) {
                        emitter.complete();
                        return;
                    }
                } else {
                    StringBuilder answer = new StringBuilder();
                    service.chat(caller, selectedMessages, modelId, structured, fragment -> {
                        answer.append(fragment);
                        send(emitter, "delta", fragment);
                    });
                    doneData = structured ? answer.toString() : "OK";
                }
                send(emitter, "done", doneData);
                if (toolRun != null) {
                    toolRun.finish();
                }
                emitter.complete();
            } catch (StreamDisconnected | com.lightningpom.controlplane.ai.AiStreamCancelledException _) {
                // The browser stopped reading or the run was cancelled. There is nobody left to receive an error
                // event, and the run context closes the model/MCP handles through the emitter callbacks.
                if (toolRun != null) {
                    toolRun.cancel();
                }
                emitter.complete();
            } catch (com.lightningpom.controlplane.ai.AiToolChatException refusal) {
                sendTerminal(emitter, "error", refusal.code());
                if (toolRun != null) {
                    toolRun.finish();
                }
                emitter.complete();
            } catch (IllegalArgumentException
                    | IllegalStateException
                    | AuthorizationException
                    | com.lightningpom.core.ai.AiCatalogException failure) {
                sendTerminal(emitter, "error", category(failure));
                emitter.complete();
            } catch (RuntimeException failure) {
                sendTerminal(emitter, "error", "UPSTREAM");
                emitter.complete();
            }
        };
        Thread.ofVirtual().start(() -> {
            if (permissions == null) {
                stream.run();
            } else {
                com.lightningpom.core.security.PermissionContext.runWith(permissions, stream);
            }
        });
        return emitter;
    }

    private static String category(RuntimeException failure) {
        if (failure instanceof AuthorizationException) {
            return "FORBIDDEN";
        }
        if (failure instanceof com.lightningpom.core.ai.AiCatalogException
                || failure.getMessage() != null && failure.getMessage().contains("no usable AI model")) {
            return "NO_MODEL";
        }
        String message =
                failure.getMessage() == null ? "" : failure.getMessage().toLowerCase(Locale.ROOT);
        if (message.contains("401") || message.contains("403")) {
            return "AUTH";
        }
        if (message.contains("429") || message.contains("quota")) {
            return "RATE_LIMIT";
        }
        if (message.contains("timeout") || message.contains("interrupted")) {
            return "TIMEOUT";
        }
        return "INVALID_REQUEST";
    }

    private static List<AiChatMessage> messages(AiChatRequest body) {
        if (body == null) {
            throw new IllegalArgumentException("a chat request is required");
        }
        List<AiChatMessage> out = new ArrayList<>();
        if (body.messages() != null) {
            if (body.messages().size() > MAX_MESSAGES) {
                throw new IllegalArgumentException("at most 40 messages are allowed");
            }
            int total = 0;
            for (AiMessageInput message : body.messages()) {
                if (message == null
                        || message.role() == null
                        || message.content() == null
                        || !List.of("user", "assistant", "system").contains(message.role())) {
                    throw new IllegalArgumentException("each message needs role user/assistant/system and content");
                }
                if (message.content().length() > MAX_PROMPT_CHARS) {
                    throw new IllegalArgumentException("each message is at most 8000 characters");
                }
                total += message.content().length();
                if (total > MAX_TOTAL_CHARS) {
                    throw new IllegalArgumentException("messages total at most 32000 characters");
                }
                out.add(new AiChatMessage(message.role(), message.content()));
            }
        }
        if (body.prompt() != null && !body.prompt().isBlank()) {
            if (body.prompt().length() > MAX_PROMPT_CHARS) {
                throw new IllegalArgumentException("a prompt is at most 8000 characters");
            }
            out.add(new AiChatMessage("user", body.prompt()));
        }
        if (out.isEmpty() || out.stream().noneMatch(message -> "user".equals(message.role()))) {
            throw new IllegalArgumentException("at least one user message is required");
        }
        return List.copyOf(out);
    }

    private static Provider provider(AiProviderBody body, UUID id) {
        if (body == null) {
            throw new IllegalArgumentException("a provider body is required");
        }
        return new Provider(
                id,
                body.providerCode(),
                body.name(),
                body.logoKey(),
                body.baseUrl(),
                body.capabilities(),
                body.sortOrder() == null ? 0 : body.sortOrder(),
                body.enabled() == null || body.enabled(),
                Instant.EPOCH,
                Instant.EPOCH);
    }

    private static Model model(AiModelBody body) {
        if (body == null) {
            throw new IllegalArgumentException("a model body is required");
        }
        if (body.providerId() == null || body.providerId().isBlank()) {
            throw new IllegalArgumentException("providerId is required");
        }
        return new Model(
                null,
                uuid(body.providerId()),
                body.modelType(),
                body.modelName(),
                body.displayName(),
                Map.of(),
                // Reasoning parameters stay out in P0, but capability flags (toolCalling) must survive:
                // resolveToolChat reads model.extData() and the console writes exactly this field.
                body.extData() == null ? Map.of() : Map.copyOf(body.extData()),
                body.sortOrder() == null ? 0 : body.sortOrder(),
                body.enabled() == null || body.enabled(),
                Instant.EPOCH,
                Instant.EPOCH);
    }

    private static List<UUID> ids(AiSortBody body) {
        if (body == null || body.ids() == null) {
            throw new IllegalArgumentException("ids are required");
        }
        return body.ids().stream().map(AiController::uuid).toList();
    }

    private static UUID uuid(String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException("invalid UUID: " + value, failure);
        }
    }

    private static String mask(String key) {
        return key == null || key.length() <= 4 ? "****" : "****" + key.substring(key.length() - 4);
    }

    /** Signals a disconnected browser so the upstream model call can stop instead of continuing to bill tokens. */
    private static final class StreamDisconnected extends RuntimeException {
        StreamDisconnected() {
            super("the AI event stream is no longer writable", null, false, false);
        }
    }

    private static void send(SseEmitter emitter, String name, String data) {
        try {
            synchronized (emitter) {
                emitter.send(SseEmitter.event().name(name).data(data));
            }
        } catch (IOException | IllegalStateException _) {
            throw new StreamDisconnected();
        }
    }

    private static void sendComment(SseEmitter emitter, String comment) {
        try {
            synchronized (emitter) {
                emitter.send(SseEmitter.event().comment(comment));
            }
        } catch (IOException | IllegalStateException _) {
            throw new StreamDisconnected();
        }
    }

    private static void sendTerminal(SseEmitter emitter, String name, String data) {
        try {
            send(emitter, name, data);
        } catch (StreamDisconnected _) {
            // The terminal event has no recipient after a disconnect.
        }
    }

    public record AiProviderBody(
            String providerCode,
            String name,
            String logoKey,
            String baseUrl,
            List<String> capabilities,
            Integer sortOrder,
            Boolean enabled) {}

    public record AiModelBody(
            String providerId,
            String modelType,
            String modelName,
            String displayName,
            Map<String, Object> defaultParams,
            Map<String, Object> extData,
            Integer sortOrder,
            Boolean enabled) {}

    public record AiCredentialBody(String apiKey) {}

    public record AiPreferenceBody(Boolean enabled, Boolean isDefault, Map<String, Object> paramsOverride) {}

    public record AiSortBody(List<String> ids, String providerId) {}

    public record AiMessageInput(String role, String content) {}

    public record AiChatRequest(
            String prompt,
            List<AiMessageInput> messages,
            String modelId,
            Boolean structured,
            List<UUID> mcpServerIds,
            List<UUID> datasetIds,
            Boolean kbSearch) {

        public AiChatRequest(
                String prompt,
                List<AiMessageInput> messages,
                String modelId,
                Boolean structured,
                List<UUID> mcpServerIds) {
            this(prompt, messages, modelId, structured, mcpServerIds, List.of(), Boolean.FALSE);
        }
    }
}

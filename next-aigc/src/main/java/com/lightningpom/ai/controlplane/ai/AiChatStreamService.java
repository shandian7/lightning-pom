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
package com.lightningpom.ai.controlplane.ai;

import com.lightningpom.ai.controlplane.kb.KbChatTool;
import com.lightningpom.ai.controlplane.kb.KbRagService;
import com.lightningpom.ai.controlplane.kb.KbService;
import com.lightningpom.ai.controlplane.mcp.McpJson;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Orchestrates one AI chat turn: validates KB access, injects knowledge, prepares tools, then runs the
 * model/tool stream on a virtual thread with heartbeat and cancellation.
 *
 * <p>Extracted from {@code AiController} so the HTTP layer only validates the request, checks chat
 * authorization, creates the emitter and delegates. The permission snapshot is carried explicitly across
 * the virtual-thread boundary, matching the controller's previous behaviour.
 */
public class AiChatStreamService {

    /** The chat stream's ceiling: a client that vanishes must not leave an emitter and model call alive forever. */
    private static final long SSE_TIMEOUT_MILLIS = 15 * 60_000L;

    private final AiService service;
    private final AiToolChatService toolChat;
    private final KbService kbService;
    private final KbRagService kbRag;

    public AiChatStreamService(AiService service, AiToolChatService toolChat, KbService kbService, KbRagService kbRag) {
        this.service = service;
        this.toolChat = toolChat;
        this.kbService = kbService;
        this.kbRag = kbRag;
    }

    /** The resolved inputs of one chat turn. */
    public record ChatRequest(
            String modelId,
            boolean structured,
            List<AiChatMessage> messages,
            List<UUID> mcpServerIds,
            List<UUID> datasetIds,
            boolean kbSearch) {}

    // PMD.CloseResource: the run context is owned by the virtual-thread chat execution and the emitter
    // callbacks, which finish() or cancel() it on every terminal path.
    @SuppressWarnings("PMD.CloseResource")
    public SseEmitter stream(Principal caller, ChatRequest request) {
        ChatPreparation plan = prepareChat(caller, request);
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MILLIS);
        ChatRunContext toolRun = plan.prepared() == null
                ? null
                : new ChatRunContext(UUID.randomUUID().toString());
        wireEmitter(emitter, toolRun);
        if (toolRun != null) {
            startHeartbeat(emitter, toolRun);
        }
        // Scoped values are not inherited by a new virtual thread. Carry the request's RBAC snapshot explicitly;
        // otherwise a platform administrator loses the platform bypass and custom roles fall back to static grants.
        var permissions = com.lightningpom.core.security.PermissionContext.current();
        Runnable stream = () -> executeChat(caller, plan, toolRun, emitter);
        Thread.ofVirtual().start(() -> {
            if (permissions == null) {
                stream.run();
            } else {
                com.lightningpom.core.security.PermissionContext.runWith(permissions, stream);
            }
        });
        return emitter;
    }

    private record ChatPreparation(
            String modelId,
            boolean structured,
            List<AiChatMessage> messages,
            KbRagService.Injection injection,
            AiToolChatService.Prepared prepared) {}

    private ChatPreparation prepareChat(Principal caller, ChatRequest request) {
        String modelId = request.modelId();
        boolean structured = request.structured();
        List<UUID> mcpServerIds = normalizedIds(request.mcpServerIds());
        List<UUID> datasetIds = normalizedIds(request.datasetIds());
        boolean kbSearch = request.kbSearch();
        if (!datasetIds.isEmpty() || kbSearch) {
            RoleBasedAuthorizer.require(caller, Action.USE_KB_SEARCH, caller.tenant());
        }
        List<AiChatMessage> chatMessages = request.messages();
        KbRagService.Injection injection = knowledgeInjection(caller, request, datasetIds);
        if (injection != null) {
            chatMessages = injection.messages();
        }
        List<ChatTool> builtins =
                kbSearch && kbService != null ? List.of(new KbChatTool(kbService, datasetIds)) : List.of();
        AiToolChatService.Prepared prepared = preparedTools(caller, modelId, mcpServerIds, builtins, structured);
        return new ChatPreparation(modelId, structured, chatMessages, injection, prepared);
    }

    private static List<UUID> normalizedIds(List<UUID> ids) {
        return ids == null
                ? List.of()
                : ids.stream().filter(Objects::nonNull).distinct().toList();
    }

    private KbRagService.Injection knowledgeInjection(Principal caller, ChatRequest request, List<UUID> datasetIds) {
        if (datasetIds.isEmpty()) {
            return null;
        }
        if (kbRag == null || kbService == null) {
            throw new IllegalArgumentException("knowledge-base RAG is not configured");
        }
        return kbRag.inject(caller, datasetIds, request.messages());
    }

    private AiToolChatService.Prepared preparedTools(
            Principal caller, String modelId, List<UUID> mcpServerIds, List<ChatTool> builtins, boolean structured) {
        if (mcpServerIds.isEmpty() && builtins.isEmpty()) {
            return null;
        }
        if (toolChat == null) {
            throw new IllegalArgumentException("MCP tools are not configured on this deployment");
        }
        return toolChat.prepare(caller, modelId, mcpServerIds, builtins, structured);
    }

    private static void wireEmitter(SseEmitter emitter, ChatRunContext toolRun) {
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
    }

    private static void startHeartbeat(SseEmitter emitter, ChatRunContext toolRun) {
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

    private void executeChat(Principal caller, ChatPreparation plan, ChatRunContext toolRun, SseEmitter emitter) {
        try {
            String doneData = "OK";
            announceKnowledge(emitter, plan.injection());
            AiToolChatService.Prepared selected = plan.prepared();
            if (selected != null) {
                if (runToolLoop(caller, plan, toolRun, emitter, selected)) {
                    return;
                }
            } else {
                doneData = directAnswer(caller, plan, emitter);
            }
            send(emitter, "done", doneData);
            if (toolRun != null) {
                toolRun.finish();
            }
            emitter.complete();
        } catch (StreamDisconnected | AiStreamCancelledException _) {
            // The browser stopped reading or the run was cancelled. There is nobody left to receive an error
            // event, and the run context closes the model/MCP handles through the emitter callbacks.
            cancelAndComplete(toolRun, emitter);
        } catch (AiToolChatException refusal) {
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
    }

    /** Emits the knowledge preamble; nothing is sent when the turn injected no knowledge. */
    private static void announceKnowledge(SseEmitter emitter, KbRagService.Injection injection) {
        if (injection == null) {
            return;
        }
        send(emitter, "kb_trace", McpJson.write(injection.trace()));
        if (!injection.sources().isEmpty()) {
            send(emitter, "kb_sources", McpJson.write(injection.sources()));
        }
    }

    /**
     * Runs the prepared tool loop, returning {@code true} when the run was cancelled mid-flight. A cancelled
     * run already completed the emitter and must not emit the terminal {@code done} event.
     */
    private boolean runToolLoop(
            Principal caller,
            ChatPreparation plan,
            ChatRunContext toolRun,
            SseEmitter emitter,
            AiToolChatService.Prepared selected) {
        send(emitter, "run_started", McpJson.write(Map.of("runId", toolRun.runId())));
        AiToolLoop.Result result = toolChat.execute(
                caller,
                selected,
                plan.messages(),
                fragment -> send(emitter, "delta", fragment),
                event -> send(
                        emitter, "RUNNING".equals(event.status()) ? "tool_start" : "tool_result", McpJson.write(event)),
                toolRun);
        if (result.cancelled()) {
            emitter.complete();
            return true;
        }
        return false;
    }

    /** Streams a plain model answer, returning the payload the {@code done} event carries. */
    private String directAnswer(Principal caller, ChatPreparation plan, SseEmitter emitter) {
        StringBuilder answer = new StringBuilder();
        service.chat(caller, plan.messages(), plan.modelId(), plan.structured(), fragment -> {
            answer.append(fragment);
            send(emitter, "delta", fragment);
        });
        return plan.structured() ? answer.toString() : "OK";
    }

    private static void cancelAndComplete(ChatRunContext toolRun, SseEmitter emitter) {
        if (toolRun != null) {
            toolRun.cancel();
        }
        emitter.complete();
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
        } catch (StreamDisconnected bestEffortFailure) {
            // The terminal event has no recipient after a disconnect.

            System.getLogger(AiChatStreamService.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }
}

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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lightningpom.ai.controlplane.kb.KbChatTool;
import com.lightningpom.ai.controlplane.kb.KbRagService;
import com.lightningpom.ai.controlplane.kb.KbService;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.ai.AiCatalogException;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedConstruction;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter.SseEventBuilder;

/** Unit tests for the chat stream orchestration extracted from {@code AiController}. */
class AiChatStreamServiceTest {

    private static final Principal CALLER = new Principal("admin", TenantId.STANDALONE, Set.of());
    private static final Principal KB_CALLER = new Principal("kb-admin", TenantId.STANDALONE, Set.of(Role.OWNER));
    private static final String MODEL_ID = UUID.randomUUID().toString();

    private final AiService service = mock(AiService.class);
    private final AiToolChatService toolChat = mock(AiToolChatService.class);
    private final KbService kbService = mock(KbService.class);
    private final KbRagService kbRag = mock(KbRagService.class);

    @Test
    void plainChatStreamsDeltasThenCompletes() {
        AtomicBoolean called = new AtomicBoolean();
        doAnswer(invocation -> {
                    Consumer<String> delta = invocation.getArgument(4);
                    delta.accept("hello");
                    called.set(true);
                    return "hello";
                })
                .when(service)
                .chat(any(), anyList(), any(), anyBoolean(), any());

        AiChatStreamService streamService = new AiChatStreamService(service, null, null, null);
        List<String> chunks = captureEvents(
                streamService,
                CALLER,
                new AiChatStreamService.ChatRequest(
                        MODEL_ID, false, List.of(new AiChatMessage("user", "hi")), null, null, false),
                "done");

        assertNotNull(streamService);
        assertTrue(called.get(), "the virtual thread must run the model call");
        assertTrue(hasEvent(chunks, "delta"));
        assertTrue(hasEvent(chunks, "done"));
        assertFalse(hasEvent(chunks, "error"));
    }

    @Test
    void structuredChatStreamsTheAnswerAsTheDoneData() {
        doAnswer(invocation -> {
                    Consumer<String> delta = invocation.getArgument(4);
                    delta.accept("{\"answer\":1}");
                    return "{\"answer\":1}";
                })
                .when(service)
                .chat(any(), anyList(), any(), anyBoolean(), any());

        AiChatStreamService streamService = new AiChatStreamService(service, null, null, null);
        List<String> chunks = captureEvents(
                streamService,
                CALLER,
                new AiChatStreamService.ChatRequest(
                        MODEL_ID, true, List.of(new AiChatMessage("user", "hi")), null, null, false),
                "done");

        assertTrue(chunks.stream().anyMatch(chunk -> chunk.contains("{\"answer\":1}")));
        assertTrue(hasEvent(chunks, "done"));
    }

    @Test
    void knowledgeDatasetAccessIsCheckedBeforeTheEmitterExists() {
        AiChatStreamService streamService = new AiChatStreamService(service, toolChat, kbService, kbRag);
        UUID dataset = UUID.randomUUID();
        AiChatStreamService.ChatRequest request = new AiChatStreamService.ChatRequest(
                null, false, List.of(new AiChatMessage("user", "hi")), null, List.of(dataset), false);

        assertThrows(AuthorizationException.class, () -> streamService.stream(CALLER, request));

        UUID allowedDataset = UUID.randomUUID();
        AiChatStreamService.ChatRequest allowed = new AiChatStreamService.ChatRequest(
                null, false, List.of(new AiChatMessage("user", "hi")), null, List.of(allowedDataset), false);
        assertThrows(
                IllegalArgumentException.class,
                () -> new AiChatStreamService(service, null, null, null).stream(KB_CALLER, allowed));
    }

    @Test
    @SuppressWarnings("unchecked")
    void knowledgeInjectionDeduplicatesDatasetsAndStreamsTraceAndSources() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        ArgumentCaptor<List<UUID>> datasets = ArgumentCaptor.forClass(List.class);
        stubInjection(first, datasets);
        when(service.chat(eq(KB_CALLER), anyList(), any(), anyBoolean(), any())).thenReturn("ok");

        AiChatStreamService streamService = new AiChatStreamService(service, toolChat, kbService, kbRag);
        List<String> chunks = captureEvents(
                streamService,
                KB_CALLER,
                new AiChatStreamService.ChatRequest(
                        null,
                        false,
                        List.of(new AiChatMessage("user", "hi")),
                        null,
                        List.of(first, second, first),
                        false),
                "done");

        assertEquals(List.of(first, second), datasets.getValue());
        assertTrue(hasEvent(chunks, "kb_trace"));
        assertTrue(hasEvent(chunks, "kb_sources"));
        assertFalse(hasEvent(chunks, "run_started"));
        assertTrue(hasEvent(chunks, "done"));
        verify(toolChat, never()).prepare(any(), any(), anyList(), anyList(), anyBoolean());
    }

    @Test
    @SuppressWarnings("unchecked")
    void kbSearchPreparesTheBuiltinToolInsteadOfThePlainChatPath() {
        ArgumentCaptor<List<ChatTool>> builtins = ArgumentCaptor.forClass(List.class);
        stubToolRun(builtins, "done", false);

        AiChatStreamService streamService = new AiChatStreamService(service, toolChat, kbService, kbRag);
        List<String> chunks = captureEvents(
                streamService,
                KB_CALLER,
                new AiChatStreamService.ChatRequest(
                        null, false, List.of(new AiChatMessage("user", "hi")), null, null, true),
                "done");

        assertEquals(1, builtins.getValue().size());
        assertTrue(builtins.getValue().getFirst() instanceof KbChatTool);
        assertTrue(hasEvent(chunks, "run_started"));
        assertFalse(hasEvent(chunks, "kb_trace"));
        verify(service, never()).chat(any(), anyList(), any(), anyBoolean(), any());
    }

    @Test
    void aCancelledToolRunCompletesWithoutADoneEvent() {
        ArgumentCaptor<List<ChatTool>> builtins = ArgumentCaptor.forClass(List.class);
        stubToolRun(builtins, "", true);

        AiChatStreamService streamService = new AiChatStreamService(service, toolChat, kbService, kbRag);
        List<String> chunks = captureEvents(
                streamService,
                KB_CALLER,
                new AiChatStreamService.ChatRequest(
                        null, false, List.of(new AiChatMessage("user", "hi")), List.of(UUID.randomUUID()), null, false),
                "run_started");

        assertTrue(hasEvent(chunks, "run_started"));
        assertFalse(hasEvent(chunks, "done"));
    }

    @Test
    void emitterTimeoutCompletesTheResponse() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        doAnswer(invocation -> {
                    started.countDown();
                    release.await(5, TimeUnit.SECONDS);
                    finished.countDown();
                    return "late";
                })
                .when(service)
                .chat(any(), anyList(), any(), anyBoolean(), any());

        AtomicReference<Runnable> onTimeout = new AtomicReference<>();
        AtomicBoolean completed = new AtomicBoolean();
        try (MockedConstruction<SseEmitter> mocked = mockConstruction(SseEmitter.class, (emitter, context) -> {
            doAnswer(invocation -> {
                        onTimeout.set(invocation.getArgument(0));
                        return null;
                    })
                    .when(emitter)
                    .onTimeout(any(Runnable.class));
            doAnswer(invocation -> {
                        completed.set(true);
                        return null;
                    })
                    .when(emitter)
                    .complete();
        })) {
            new AiChatStreamService(service, null, null, null)
                    .stream(
                            CALLER,
                            new AiChatStreamService.ChatRequest(
                                    MODEL_ID, false, List.of(new AiChatMessage("user", "hi")), null, null, false));
            assertTrue(started.await(5, TimeUnit.SECONDS), "the model call must start before the timeout fires");
            assertNotNull(onTimeout.get(), "the emitter must register a timeout handler");
            onTimeout.get().run();
            assertTrue(completed.get(), "a timed-out stream must complete the emitter");
            release.countDown();
            assertTrue(finished.await(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void emitterErrorCancelsTheActiveToolRun() throws Exception {
        assertDisconnectCancelsToolRun(false);
    }

    @Test
    void emitterCompletionCancelsAnUnfinishedToolRun() throws Exception {
        assertDisconnectCancelsToolRun(true);
    }

    private void assertDisconnectCancelsToolRun(boolean completion) throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        AtomicReference<ChatRunContext> toolRun = new AtomicReference<>();
        AiService.EffectiveConfig model = new AiService.EffectiveConfig(
                "m", "http://localhost", "k", false, "PROVIDER", null, null, null, null, "CHAT");
        AiToolChatService.Prepared prepared = new AiToolChatService.Prepared(model, List.of());
        doReturn(prepared).when(toolChat).prepare(eq(KB_CALLER), any(), anyList(), anyList(), anyBoolean());
        doAnswer(invocation -> {
                    ChatRunContext run = invocation.getArgument(5);
                    toolRun.set(run);
                    started.countDown();
                    release.await(5, TimeUnit.SECONDS);
                    finished.countDown();
                    return new AiToolLoop.Result("", 1, 0, 0, run.cancelled());
                })
                .when(toolChat)
                .execute(eq(KB_CALLER), eq(prepared), anyList(), any(), any(), any());

        AtomicReference<Runnable> onCompletion = new AtomicReference<>();
        AtomicReference<Consumer<Throwable>> onError = new AtomicReference<>();
        try (MockedConstruction<SseEmitter> mocked = mockConstruction(SseEmitter.class, (emitter, context) -> {
            doAnswer(invocation -> {
                        onCompletion.set(invocation.getArgument(0));
                        return null;
                    })
                    .when(emitter)
                    .onCompletion(any(Runnable.class));
            doAnswer(invocation -> {
                        onError.set(invocation.getArgument(0));
                        return null;
                    })
                    .when(emitter)
                    .onError(any());
            doAnswer(invocation -> null).when(emitter).complete();
        })) {
            new AiChatStreamService(service, toolChat, null, null)
                    .stream(
                            KB_CALLER,
                            new AiChatStreamService.ChatRequest(
                                    null,
                                    false,
                                    List.of(new AiChatMessage("user", "hi")),
                                    List.of(UUID.randomUUID()),
                                    null,
                                    false));
            assertTrue(started.await(5, TimeUnit.SECONDS), "the tool loop must start before the disconnect");
            assertNotNull(toolRun.get());
            if (completion) {
                assertNotNull(onCompletion.get());
                onCompletion.get().run();
            } else {
                assertNotNull(onError.get());
                onError.get().accept(new IllegalStateException("client disconnected"));
            }
            assertTrue(toolRun.get().cancelled(), "a disconnected stream must cancel the active tool run");
            release.countDown();
            assertTrue(finished.await(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void failuresMapToTheirTerminalErrorCategories() {
        List<Object[]> cases = List.of(
                new Object[] {new AuthorizationException("denied"), "FORBIDDEN"},
                new Object[] {new AiCatalogException("no usable AI model"), "NO_MODEL"},
                new Object[] {new IllegalStateException("HTTP 401 from provider"), "AUTH"},
                new Object[] {new IllegalStateException("HTTP 429 quota exceeded"), "RATE_LIMIT"},
                new Object[] {new IllegalStateException("read timeout"), "TIMEOUT"},
                new Object[] {new IllegalStateException("malformed request"), "INVALID_REQUEST"},
                new Object[] {new RuntimeException("boom"), "UPSTREAM"});
        for (Object[] entry : cases) {
            RuntimeException failure = (RuntimeException) entry[0];
            String expected = (String) entry[1];
            AtomicBoolean called = new AtomicBoolean();
            doAnswer(invocation -> {
                        called.set(true);
                        throw failure;
                    })
                    .when(service)
                    .chat(any(), anyList(), any(), anyBoolean(), any());
            AiChatStreamService streamService = new AiChatStreamService(service, null, null, null);
            List<String> chunks = captureEvents(
                    streamService,
                    CALLER,
                    new AiChatStreamService.ChatRequest(
                            null, false, List.of(new AiChatMessage("user", "hi")), null, null, false),
                    "error");
            assertTrue(called.get());
            assertTrue(hasEvent(chunks, "error"), "expected an error event for " + expected);
            assertTrue(
                    chunks.stream().anyMatch(chunk -> chunk.contains(expected)),
                    "expected category " + expected + " in " + chunks);
        }
    }

    @Test
    void mcpToolsNotConfiguredIsRejectedBeforeStreaming() {
        AiChatStreamService streamService = new AiChatStreamService(service, null, null, null);
        AiChatStreamService.ChatRequest request = new AiChatStreamService.ChatRequest(
                null, false, List.of(new AiChatMessage("user", "hi")), List.of(UUID.randomUUID()), null, false);

        assertThrows(IllegalArgumentException.class, () -> streamService.stream(KB_CALLER, request));
    }

    @SuppressWarnings("unchecked")
    private void stubInjection(UUID datasetId, ArgumentCaptor<List<UUID>> datasets) {
        UUID documentId = UUID.randomUUID();
        KbRagService.Injection injection = new KbRagService.Injection(
                List.of(new AiChatMessage("user", "hi")),
                List.of(new KbRagService.Source(documentId, datasetId, "备份手册", "章节", 0.9, 0)),
                new KbRagService.Trace("INJECT", "OK", 3, "sources=1"));
        doReturn(injection).when(kbRag).inject(eq(KB_CALLER), datasets.capture(), anyList());
    }

    private AiToolChatService.Prepared stubToolRun(
            ArgumentCaptor<List<ChatTool>> builtins, String answer, boolean cancelled) {
        AiService.EffectiveConfig model = new AiService.EffectiveConfig(
                "m", "http://localhost", "k", false, "PROVIDER", null, null, null, null, "CHAT");
        AiToolChatService.Prepared prepared = new AiToolChatService.Prepared(model, List.of());
        doReturn(prepared).when(toolChat).prepare(eq(KB_CALLER), any(), anyList(), builtins.capture(), anyBoolean());
        doReturn(new AiToolLoop.Result(answer, 1, 0, 0, cancelled))
                .when(toolChat)
                .execute(eq(KB_CALLER), eq(prepared), anyList(), any(), any(), any());
        return prepared;
    }

    private static List<String> captureEvents(
            AiChatStreamService streamService,
            Principal caller,
            AiChatStreamService.ChatRequest request,
            String terminalEvent) {
        List<String> chunks = Collections.synchronizedList(new ArrayList<>());
        try (MockedConstruction<SseEmitter> mocked = mockConstruction(SseEmitter.class, (emitter, context) -> {
            Runnable[] onCompletion = new Runnable[1];
            doAnswer(invocation -> {
                        onCompletion[0] = invocation.getArgument(0);
                        return null;
                    })
                    .when(emitter)
                    .onCompletion(any(Runnable.class));
            doAnswer(invocation -> {
                        if (onCompletion[0] != null) {
                            onCompletion[0].run();
                        }
                        return null;
                    })
                    .when(emitter)
                    .complete();
            doAnswer(invocation -> {
                        SseEventBuilder builder = invocation.getArgument(0);
                        for (ResponseBodyEmitter.DataWithMediaType data : builder.build()) {
                            chunks.add(String.valueOf(data.getData()));
                        }
                        return null;
                    })
                    .when(emitter)
                    .send(any(SseEventBuilder.class));
        })) {
            streamService.stream(caller, request);
            Awaitility.await()
                    .atMost(Duration.ofSeconds(5))
                    .until(() -> chunks.stream().anyMatch(chunk -> chunk.contains("event:" + terminalEvent)));
        }
        return List.copyOf(chunks);
    }

    private static boolean hasEvent(List<String> chunks, String name) {
        return chunks.stream().anyMatch(chunk -> chunk.contains("event:" + name));
    }
}

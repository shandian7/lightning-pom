package com.lightningpom.controlplane.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lightningpom.controlplane.ai.AiCatalogService;
import com.lightningpom.controlplane.ai.AiChatMessage;
import com.lightningpom.controlplane.ai.AiService;
import com.lightningpom.controlplane.ai.AiToolChatService;
import com.lightningpom.controlplane.ai.AiToolLoop;
import com.lightningpom.controlplane.ai.ChatTool;
import com.lightningpom.controlplane.kb.KbChatTool;
import com.lightningpom.controlplane.kb.KbRagService;
import com.lightningpom.controlplane.kb.KbService;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.ai.AiCatalogException;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedConstruction;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter.SseEventBuilder;

class AiControllerTest {
    private static final Principal CALLER = new Principal("admin", TenantId.STANDALONE, Set.of());
    private static final Principal KB_CALLER = new Principal("kb-admin", TenantId.STANDALONE, Set.of(Role.OWNER));
    private static final UUID PROVIDER_ID = UUID.randomUUID();
    private static final UUID MODEL_ID = UUID.randomUUID();

    private final AiService service = mock(AiService.class);
    private final AiCatalogService catalog = mock(AiCatalogService.class);
    private final AiController controller = new AiController(service, catalog);

    @Test
    void configMasksTheKeyAndHandlesAnUnconfiguredInstallation() {
        UUID modelId = UUID.randomUUID();
        UUID providerId = UUID.randomUUID();
        when(service.effective(CALLER, null))
                .thenReturn(new AiService.EffectiveConfig(
                        "gpt-4o-mini",
                        "https://api.openai.com/v1",
                        "sk-secret-1234",
                        true,
                        "PROVIDER",
                        modelId,
                        providerId,
                        "OpenAI",
                        "GPT-4o mini",
                        "CHAT"));
        when(service.legacyVariablesPresent(CALLER)).thenReturn(true);
        when(service.chatAvailable(CALLER)).thenReturn(true);
        when(service.embeddingAvailable(CALLER)).thenReturn(false);

        AiController.AiConfigView view = controller.config(CALLER);

        assertEquals("PROVIDER", view.source());
        assertEquals("****1234", view.apiKeyMasked());
        assertEquals(modelId, view.modelId());
        assertEquals(providerId, view.providerId());
        assertEquals("OpenAI", view.providerName());
        assertEquals("GPT-4o mini", view.displayName());
        assertTrue(view.tenantOverride());
        assertTrue(view.legacyVariablesPresent());
        assertTrue(view.chatAvailable());
        assertFalse(view.embeddingAvailable());

        when(service.effective(CALLER, null)).thenReturn(null);
        AiController.AiConfigView empty = controller.config(CALLER);
        assertEquals("NONE", empty.source());
        assertEquals("****", empty.apiKeyMasked());
        assertNull(empty.modelId());
        assertNull(empty.providerId());
        assertNull(empty.providerName());
        assertNull(empty.model());
        assertNull(empty.displayName());
        assertNull(empty.baseUrl());
        assertFalse(empty.tenantOverride());
    }

    @Test
    void catalogEndpointsDelegateToTheCatalogService() {
        AiCatalogService.ProviderView providerView = providerView();
        AiCatalogService.ModelView modelView = modelView();
        when(catalog.providers(CALLER)).thenReturn(List.of(providerView));
        when(catalog.providerView(eq(CALLER), any())).thenReturn(providerView);
        when(catalog.createProvider(eq(CALLER), any())).thenReturn(provider());
        when(catalog.updateProvider(eq(CALLER), any(), any())).thenReturn(provider());
        when(catalog.models(eq(CALLER), any(), any())).thenReturn(List.of(modelView));
        when(catalog.modelView(eq(CALLER), any())).thenReturn(modelView);
        when(catalog.createModel(eq(CALLER), any())).thenReturn(model());
        when(catalog.updateModel(eq(CALLER), any(), any())).thenReturn(model());
        when(catalog.preference(eq(CALLER), any(), any(), any(), any())).thenReturn(modelView);
        when(service.check(eq(CALLER), any(), any()))
                .thenReturn(new AiService.CheckResult(true, "OK", "reachable", "gpt-4o-mini"));

        assertEquals(List.of(providerView), controller.providers(CALLER));
        assertEquals(providerView, controller.providerCreate(CALLER, providerBody()));
        assertEquals(providerView, controller.providerUpdate(CALLER, PROVIDER_ID.toString(), providerBody()));
        controller.providerDelete(CALLER, PROVIDER_ID.toString());
        controller.providerSort(CALLER, new AiController.AiSortBody(List.of(PROVIDER_ID.toString()), null));
        controller.credentialPut(CALLER, PROVIDER_ID.toString(), new AiController.AiCredentialBody("sk-key"));
        controller.credentialPut(CALLER, PROVIDER_ID.toString(), null);
        controller.credentialDelete(CALLER, PROVIDER_ID.toString());
        assertEquals(
                "OK",
                controller.providerCheck(CALLER, PROVIDER_ID.toString(), null).category());

        assertEquals(List.of(modelView), controller.models(CALLER, null, null));
        assertEquals(List.of(modelView), controller.models(CALLER, "  ", "CHAT"));
        assertEquals(List.of(modelView), controller.models(CALLER, PROVIDER_ID.toString(), null));
        assertEquals(modelView, controller.modelCreate(CALLER, modelBody()));
        assertEquals(modelView, controller.modelUpdate(CALLER, MODEL_ID.toString(), modelBody()));
        controller.modelDelete(CALLER, MODEL_ID.toString());
        controller.modelSort(CALLER, new AiController.AiSortBody(List.of(MODEL_ID.toString()), PROVIDER_ID.toString()));
        assertEquals(
                modelView,
                controller.preference(
                        CALLER, MODEL_ID.toString(), new AiController.AiPreferenceBody(true, true, Map.of())));

        verify(catalog).deleteProvider(CALLER, PROVIDER_ID);
        verify(catalog).sortProviders(CALLER, List.of(PROVIDER_ID));
        verify(catalog).putCredential(CALLER, PROVIDER_ID, "sk-key");
        verify(catalog).putCredential(CALLER, PROVIDER_ID, null);
        verify(catalog).deleteCredential(CALLER, PROVIDER_ID);
        verify(catalog).sortModels(CALLER, List.of(MODEL_ID), PROVIDER_ID);
    }

    @Test
    void malformedCatalogBodiesAreRejectedBeforeDelegation() {
        assertThrows(IllegalArgumentException.class, () -> controller.providerCreate(CALLER, null));
        assertThrows(IllegalArgumentException.class, () -> controller.providerDelete(CALLER, "not-a-uuid"));
        assertThrows(IllegalArgumentException.class, () -> controller.providerSort(CALLER, null));
        assertThrows(IllegalArgumentException.class, () -> controller.modelCreate(CALLER, null));
        assertThrows(
                IllegalArgumentException.class,
                () -> controller.modelCreate(
                        CALLER, new AiController.AiModelBody(" ", "CHAT", "gpt", "GPT", Map.of(), Map.of(), 0, true)));
        assertThrows(
                IllegalArgumentException.class,
                () -> controller.modelSort(CALLER, new AiController.AiSortBody(List.of(MODEL_ID.toString()), null)));
        assertThrows(IllegalArgumentException.class, () -> controller.preference(CALLER, MODEL_ID.toString(), null));
    }

    @Test
    void chatRejectsMalformedRequestsSynchronously() {
        assertThrows(IllegalArgumentException.class, () -> controller.chat(CALLER, null));

        List<AiController.AiMessageInput> tooMany = new ArrayList<>();
        for (int i = 0; i < 41; i++) {
            tooMany.add(new AiController.AiMessageInput("user", "hello"));
        }
        assertThrows(
                IllegalArgumentException.class,
                () -> controller.chat(CALLER, new AiController.AiChatRequest(null, tooMany, null, false, null)));

        assertThrows(
                IllegalArgumentException.class,
                () -> controller.chat(
                        CALLER,
                        new AiController.AiChatRequest(
                                null, List.of(new AiController.AiMessageInput("tool", "hello")), null, false, null)));
        assertThrows(
                IllegalArgumentException.class,
                () -> controller.chat(
                        CALLER,
                        new AiController.AiChatRequest(
                                null,
                                List.of(new AiController.AiMessageInput("user", "x".repeat(8001))),
                                null,
                                false,
                                null)));

        List<AiController.AiMessageInput> tooLong = List.of(
                new AiController.AiMessageInput("user", "x".repeat(16_001)),
                new AiController.AiMessageInput("assistant", "y".repeat(16_001)));
        assertThrows(
                IllegalArgumentException.class,
                () -> controller.chat(CALLER, new AiController.AiChatRequest(null, tooLong, null, false, null)));
        assertThrows(
                IllegalArgumentException.class,
                () -> controller.chat(
                        CALLER, new AiController.AiChatRequest("x".repeat(8001), null, null, false, null)));
        assertThrows(
                IllegalArgumentException.class,
                () -> controller.chat(
                        CALLER,
                        new AiController.AiChatRequest(
                                null, List.of(new AiController.AiMessageInput("assistant", "hi")), null, false, null)));
    }

    @Test
    void chatStreamsDeltasThenCompletes() {
        AtomicBoolean called = new AtomicBoolean();
        doAnswer(invocation -> {
                    Consumer<String> delta = invocation.getArgument(4);
                    delta.accept("hello");
                    called.set(true);
                    return "hello";
                })
                .when(service)
                .chat(any(), anyList(), any(), anyBoolean(), any());

        SseEmitter emitter = controller.chat(
                CALLER,
                new AiController.AiChatRequest(
                        "hi", List.of(new AiController.AiMessageInput("user", "hi")), MODEL_ID.toString(), true, null));

        assertNotNull(emitter);
        Awaitility.await().atMost(Duration.ofSeconds(5)).untilTrue(called);
    }

    @Test
    void chatMapsDifferentFailuresToTheirTerminalCategories() throws Exception {
        List<RuntimeException> failures = List.of(
                new AuthorizationException("denied"),
                new AiCatalogException("no usable AI model"),
                new IllegalStateException("HTTP 401 from provider"),
                new IllegalStateException("HTTP 429 quota exceeded"),
                new IllegalStateException("read timeout"),
                new IllegalStateException("malformed request"));
        for (RuntimeException failure : failures) {
            AtomicBoolean called = new AtomicBoolean();
            doAnswer(invocation -> {
                        called.set(true);
                        throw failure;
                    })
                    .when(service)
                    .chat(any(), anyList(), any(), anyBoolean(), any());
            SseEmitter emitter = controller.chat(
                    CALLER,
                    new AiController.AiChatRequest(
                            null, List.of(new AiController.AiMessageInput("user", "hi")), null, false, null));
            assertNotNull(emitter);
            Awaitility.await().atMost(Duration.ofSeconds(5)).untilTrue(called);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void aChatWithOnlyDatasetIdsDeduplicatesThemAndStreamsTheKnowledgeTraceAndSources() {
        AiToolChatService toolChat = mock(AiToolChatService.class);
        KbService kbService = mock(KbService.class);
        KbRagService kbRag = mock(KbRagService.class);
        AiController controller = new AiController(service, catalog, toolChat, kbService, kbRag);

        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID documentId = UUID.randomUUID();
        KbRagService.Injection injection = new KbRagService.Injection(
                List.of(new AiChatMessage("user", "hi")),
                List.of(new KbRagService.Source(documentId, first, "备份手册", "章节", 0.9, 0)),
                new KbRagService.Trace("INJECT", "OK", 3, "sources=1"));
        ArgumentCaptor<List<UUID>> datasets = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<List<AiChatMessage>> sent = ArgumentCaptor.forClass(List.class);
        when(kbRag.inject(eq(KB_CALLER), datasets.capture(), anyList())).thenReturn(injection);
        when(service.chat(eq(KB_CALLER), sent.capture(), any(), anyBoolean(), any()))
                .thenReturn("ok");

        List<String> chunks = chatCapturingSseEvents(
                controller,
                KB_CALLER,
                new AiController.AiChatRequest(
                        "hi", List.of(), null, false, null, List.of(first, second, first), Boolean.FALSE));

        assertEquals(List.of(first, second), datasets.getValue(), "duplicate dataset ids are removed");
        assertTrue(hasEvent(chunks, "kb_trace"), "the trace must be streamed");
        assertTrue(hasEvent(chunks, "kb_sources"), "the sources must be streamed");
        assertFalse(hasEvent(chunks, "run_started"), "no tools were selected");
        assertFalse(hasEvent(chunks, "error"));
        assertTrue(hasEvent(chunks, "done"));
        assertEquals("hi", sent.getValue().getFirst().content());
        verify(toolChat, never()).prepare(any(), any(), anyList(), anyList(), anyBoolean());
    }

    @Test
    @SuppressWarnings("unchecked")
    void selectingKbSearchPreparesTheBuiltinToolInsteadOfThePlainChatPath() {
        AiToolChatService toolChat = mock(AiToolChatService.class);
        KbService kbService = mock(KbService.class);
        KbRagService kbRag = mock(KbRagService.class);
        AiController controller = new AiController(service, catalog, toolChat, kbService, kbRag);

        AiService.EffectiveConfig model = new AiService.EffectiveConfig(
                "m", "http://localhost", "k", false, "PROVIDER", null, null, null, null, "CHAT");
        AiToolChatService.Prepared prepared = new AiToolChatService.Prepared(model, List.of());
        ArgumentCaptor<List<ChatTool>> builtins = ArgumentCaptor.forClass(List.class);
        when(toolChat.prepare(eq(KB_CALLER), any(), anyList(), builtins.capture(), anyBoolean()))
                .thenReturn(prepared);
        when(toolChat.execute(eq(KB_CALLER), eq(prepared), anyList(), any(), any(), any()))
                .thenReturn(new AiToolLoop.Result("done", 1, 0, 0, false));

        List<String> chunks = chatCapturingSseEvents(
                controller,
                KB_CALLER,
                new AiController.AiChatRequest("hi", List.of(), null, false, null, null, Boolean.TRUE));

        assertEquals(1, builtins.getValue().size());
        assertTrue(builtins.getValue().getFirst() instanceof KbChatTool);
        assertTrue(hasEvent(chunks, "run_started"));
        assertFalse(hasEvent(chunks, "kb_trace"));
        verify(toolChat).execute(eq(KB_CALLER), eq(prepared), anyList(), any(), any(), any());
        verify(service, never()).chat(any(), anyList(), any(), anyBoolean(), any());
    }

    @Test
    void aFailedKnowledgeTraceIsReportedWithoutTurningIntoAnSseError() {
        AiToolChatService toolChat = mock(AiToolChatService.class);
        KbService kbService = mock(KbService.class);
        KbRagService kbRag = mock(KbRagService.class);
        AiController controller = new AiController(service, catalog, toolChat, kbService, kbRag);

        UUID datasetId = UUID.randomUUID();
        KbRagService.Injection injection = new KbRagService.Injection(
                List.of(new AiChatMessage("user", "hi")),
                List.of(),
                new KbRagService.Trace("RETRIEVE", "FAILED", 4, "IllegalStateException"));
        when(kbRag.inject(eq(KB_CALLER), anyList(), anyList())).thenReturn(injection);
        when(service.chat(eq(KB_CALLER), anyList(), any(), anyBoolean(), any())).thenReturn("ok");

        List<String> chunks = chatCapturingSseEvents(
                controller,
                KB_CALLER,
                new AiController.AiChatRequest("hi", List.of(), null, false, null, List.of(datasetId), Boolean.FALSE));

        assertTrue(hasEvent(chunks, "kb_trace"), "the degraded trace is still reported");
        assertTrue(chunks.stream().anyMatch(chunk -> chunk.contains("FAILED")));
        assertFalse(hasEvent(chunks, "error"), "a failed trace is not an SSE error event");
        assertTrue(hasEvent(chunks, "done"));
    }

    private static List<String> chatCapturingSseEvents(
            AiController controller, Principal caller, AiController.AiChatRequest request) {
        List<String> chunks = Collections.synchronizedList(new ArrayList<>());
        try (MockedConstruction<SseEmitter> mocked = mockConstruction(SseEmitter.class, (emitter, context) -> {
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
            controller.chat(caller, request);
            Awaitility.await()
                    .atMost(Duration.ofSeconds(5))
                    .until(() -> chunks.stream().anyMatch(chunk -> chunk.contains("event:done")));
        }
        return List.copyOf(chunks);
    }

    private static boolean hasEvent(List<String> chunks, String name) {
        return chunks.stream().anyMatch(chunk -> chunk.contains("event:" + name));
    }

    private static AiController.AiProviderBody providerBody() {
        return new AiController.AiProviderBody(
                "openai", "OpenAI", null, "https://api.openai.com/v1", List.of("CHAT"), 0, true);
    }

    private static AiController.AiModelBody modelBody() {
        return new AiController.AiModelBody(
                PROVIDER_ID.toString(), "CHAT", "gpt-4o-mini", "GPT-4o mini", Map.of(), Map.of(), 0, true);
    }

    private static com.lightningpom.core.ai.AiCatalogStore.Provider provider() {
        return new com.lightningpom.core.ai.AiCatalogStore.Provider(
                PROVIDER_ID,
                "openai",
                "OpenAI",
                null,
                "https://api.openai.com/v1",
                List.of("CHAT"),
                0,
                true,
                java.time.Instant.EPOCH,
                java.time.Instant.EPOCH);
    }

    private static com.lightningpom.core.ai.AiCatalogStore.Model model() {
        return new com.lightningpom.core.ai.AiCatalogStore.Model(
                MODEL_ID,
                PROVIDER_ID,
                "CHAT",
                "gpt-4o-mini",
                "GPT-4o mini",
                Map.of(),
                Map.of(),
                0,
                true,
                java.time.Instant.EPOCH,
                java.time.Instant.EPOCH);
    }

    private static AiCatalogService.ProviderView providerView() {
        return new AiCatalogService.ProviderView(
                PROVIDER_ID,
                "openai",
                "OpenAI",
                null,
                "https://api.openai.com/v1",
                List.of("CHAT"),
                0,
                true,
                true,
                1,
                0L,
                0L);
    }

    private static AiCatalogService.ModelView modelView() {
        return new AiCatalogService.ModelView(
                MODEL_ID,
                PROVIDER_ID,
                "openai",
                "OpenAI",
                true,
                "CHAT",
                "gpt-4o-mini",
                "GPT-4o mini",
                Map.of(),
                Map.of(),
                0,
                true,
                true,
                true,
                Map.of(),
                true,
                true);
    }
}

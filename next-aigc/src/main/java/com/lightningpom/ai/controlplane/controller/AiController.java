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
package com.lightningpom.ai.controlplane.controller;

import com.lightningpom.ai.controlplane.ai.AiCatalogService;
import com.lightningpom.ai.controlplane.ai.AiChatMessage;
import com.lightningpom.ai.controlplane.ai.AiChatStreamService;
import com.lightningpom.ai.controlplane.ai.AiService;
import com.lightningpom.ai.controlplane.ai.AiToolChatService;
import com.lightningpom.ai.controlplane.ai.ModelView;
import com.lightningpom.ai.controlplane.kb.KbRagService;
import com.lightningpom.ai.controlplane.kb.KbService;
import com.lightningpom.core.security.Principal;
import java.util.List;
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

    private final AiService service;
    private final AiCatalogService catalog;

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
        this.streamService = new AiChatStreamService(service, toolChat, kbService, kbRag);
    }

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
                effective == null ? "****" : AiRequestParsing.mask(effective.apiKey()),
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
        return catalog.providerView(caller, catalog.createProvider(caller, AiRequestParsing.provider(body, null)));
    }

    @PutMapping("/providers/{id}")
    public AiCatalogService.ProviderView providerUpdate(
            @AuthenticationPrincipal Principal caller, @PathVariable String id, @RequestBody AiProviderBody body) {
        return catalog.providerView(
                caller,
                catalog.updateProvider(
                        caller, AiRequestParsing.uuid(id), AiRequestParsing.provider(body, AiRequestParsing.uuid(id))));
    }

    @DeleteMapping("/providers/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void providerDelete(@AuthenticationPrincipal Principal caller, @PathVariable String id) {
        catalog.deleteProvider(caller, AiRequestParsing.uuid(id));
    }

    @PutMapping("/providers/sort")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void providerSort(@AuthenticationPrincipal Principal caller, @RequestBody AiSortBody body) {
        catalog.sortProviders(caller, AiRequestParsing.ids(body));
    }

    @PutMapping("/providers/{id}/credential")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void credentialPut(
            @AuthenticationPrincipal Principal caller, @PathVariable String id, @RequestBody AiCredentialBody body) {
        catalog.putCredential(caller, AiRequestParsing.uuid(id), body == null ? null : body.apiKey());
    }

    @DeleteMapping("/providers/{id}/credential")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void credentialDelete(@AuthenticationPrincipal Principal caller, @PathVariable String id) {
        catalog.deleteCredential(caller, AiRequestParsing.uuid(id));
    }

    @PostMapping("/providers/{id}/check")
    public AiService.CheckResult providerCheck(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String id,
            @RequestBody(required = false) AiCredentialBody body) {
        return service.check(caller, AiRequestParsing.uuid(id), body == null ? null : body.apiKey());
    }

    @GetMapping("/models")
    public List<ModelView> models(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(name = "providerId", required = false) String providerId,
            @RequestParam(name = "type", required = false) String type) {
        return catalog.models(
                caller, providerId == null || providerId.isBlank() ? null : AiRequestParsing.uuid(providerId), type);
    }

    @PostMapping("/models")
    @ResponseStatus(HttpStatus.CREATED)
    public ModelView modelCreate(@AuthenticationPrincipal Principal caller, @RequestBody AiModelBody body) {
        return catalog.modelView(caller, catalog.createModel(caller, AiRequestParsing.model(body)));
    }

    @PutMapping("/models/{id}")
    public ModelView modelUpdate(
            @AuthenticationPrincipal Principal caller, @PathVariable String id, @RequestBody AiModelBody body) {
        return catalog.modelView(
                caller, catalog.updateModel(caller, AiRequestParsing.uuid(id), AiRequestParsing.model(body)));
    }

    @DeleteMapping("/models/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void modelDelete(@AuthenticationPrincipal Principal caller, @PathVariable String id) {
        catalog.deleteModel(caller, AiRequestParsing.uuid(id));
    }

    @PutMapping("/models/sort")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void modelSort(@AuthenticationPrincipal Principal caller, @RequestBody AiSortBody body) {
        if (body == null || body.providerId() == null || body.providerId().isBlank()) {
            throw new IllegalArgumentException("providerId is required when sorting models");
        }
        catalog.sortModels(caller, AiRequestParsing.ids(body), AiRequestParsing.uuid(body.providerId()));
    }

    @PutMapping("/models/{id}/preference")
    public ModelView preference(
            @AuthenticationPrincipal Principal caller, @PathVariable String id, @RequestBody AiPreferenceBody body) {
        if (body == null) {
            throw new IllegalArgumentException("a preference body is required");
        }
        return catalog.preference(
                caller, AiRequestParsing.uuid(id), body.enabled(), body.isDefault(), body.paramsOverride());
    }

    private final AiChatStreamService streamService;

    @PostMapping(
            value = "/chat",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chat(@AuthenticationPrincipal Principal caller, @RequestBody AiChatRequest body) {
        List<AiChatMessage> messages = AiRequestParsing.messages(body);
        // Authorized before the emitter exists. An SSE response has committed its 200 by the time the stream
        // runs, so a refusal raised inside it could only be an error event on a 200 - the one shape a browser
        // cannot tell apart from a working chat that said no. Checking here gives the same 403 the rest of
        // the API gives.
        service.requireChat(caller);
        return streamService.stream(
                caller,
                new AiChatStreamService.ChatRequest(
                        body == null ? null : body.modelId(),
                        body != null && Boolean.TRUE.equals(body.structured()),
                        messages,
                        body == null ? null : body.mcpServerIds(),
                        body == null ? null : body.datasetIds(),
                        body != null && Boolean.TRUE.equals(body.kbSearch())));
    }
}

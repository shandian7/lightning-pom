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
package com.lightningpom.pipeline.controlplane.controller;

import com.lightningpom.core.Uuids;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import com.lightningpom.pipeline.core.pipeline.PipelineChainEvent;
import com.lightningpom.pipeline.core.pipeline.PipelineChainInvalidException;
import com.lightningpom.pipeline.core.pipeline.PipelineChainTrigger;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionQueries;
import com.lightningpom.pipeline.core.usecase.ManagePipelineChainsUseCase;
import java.net.URI;
import java.time.Clock;
import java.util.List;
import java.util.Map;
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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Same-tenant pipeline chain configuration and dispatch-event history. */
@RestController
@RequestMapping("/api/v1")
@ConditionalOnProperty(name = "lightningpom.pipeline.enabled", havingValue = "true", matchIfMissing = true)
public class PipelineChainController {

    private final ManagePipelineChainsUseCase chains;
    private final PipelineDefinitionQueries definitions;
    private final Clock clock;

    public PipelineChainController(
            ManagePipelineChainsUseCase chains, PipelineDefinitionQueries definitions, Clock clock) {
        this.chains = chains;
        this.definitions = definitions;
        this.clock = clock;
    }

    @GetMapping("/pipelines/{id}/chains")
    public PageResult<ChainView> list(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String id,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        PageRequest page = PageRequest.of(current, size);
        List<PipelineChainTrigger> records = chains.view(caller, caller.tenant(), Uuids.repository(id));
        return PageResult.of(
                records.stream()
                        .skip(page.offset())
                        .limit(page.size())
                        .map(PipelineChainController::view)
                        .toList(),
                records.size(),
                page);
    }

    @PostMapping("/pipelines/{id}/chains")
    public ResponseEntity<ChainView> create(
            @AuthenticationPrincipal Principal caller, @PathVariable String id, @RequestBody SaveChain body) {
        ManagePipelineChainsUseCase.ChainRequest request = request(body);
        PipelineChainTrigger created =
                chains.create(caller, caller.tenant(), Uuids.repository(id), request, clock.instant());
        return ResponseEntity.created(URI.create("/api/v1/pipeline-chains/" + created.id()))
                .body(view(created));
    }

    @PatchMapping("/pipeline-chains/{chainId}")
    public ChainView update(
            @AuthenticationPrincipal Principal caller, @PathVariable String chainId, @RequestBody SaveChain body) {
        return view(
                chains.update(caller, caller.tenant(), Uuids.repository(chainId), patchRequest(body), clock.instant()));
    }

    @DeleteMapping("/pipeline-chains/{chainId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal Principal caller, @PathVariable String chainId) {
        chains.delete(caller, caller.tenant(), Uuids.repository(chainId), clock.instant());
    }

    @GetMapping("/pipeline-runs/{runId}/chain-events")
    public PageResult<ChainEventView> events(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String runId,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        return chains.events(caller, caller.tenant(), Uuids.repository(runId), PageRequest.of(current, size))
                .map(event -> eventView(event, event.tenantId()));
    }

    @GetMapping("/pipeline-chains/{chainId}/events")
    public PageResult<ChainEventView> chainEvents(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String chainId,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        return chains.chainEvents(caller, caller.tenant(), Uuids.repository(chainId), PageRequest.of(current, size))
                .map(event -> eventView(event, event.tenantId()));
    }

    private static ManagePipelineChainsUseCase.ChainRequest request(SaveChain body) {
        ManagePipelineChainsUseCase.ChainRequest request = patchRequest(body);
        if (request.downstreamDefinitionId() == null) {
            throw new PipelineChainInvalidException("downstreamDefinitionId is required");
        }
        return request;
    }

    private static ManagePipelineChainsUseCase.ChainRequest patchRequest(SaveChain body) {
        if (body == null) {
            throw new PipelineChainInvalidException("pipeline chain body is required");
        }
        return new ManagePipelineChainsUseCase.ChainRequest(
                body.downstreamDefinitionId() == null ? null : Uuids.repository(body.downstreamDefinitionId()),
                body.downstreamDefinitionVersion(),
                body.parameterMapping(),
                body.onStatus(),
                body.whenExpression(),
                body.onBusy(),
                body.queueTtlSeconds(),
                body.enabled(),
                body.grantId() == null ? null : Uuids.repository(body.grantId()));
    }

    private static ChainView view(PipelineChainTrigger chain) {
        return new ChainView(
                chain.id(),
                chain.upstreamDefinitionId(),
                chain.downstreamDefinitionId(),
                chain.downstreamDefinitionVersion(),
                chain.parameterMapping(),
                chain.onStatus(),
                chain.whenExpression(),
                chain.onBusy(),
                chain.queueTtlSeconds(),
                chain.grantId(),
                chain.enabled(),
                chain.createdAt().toEpochMilli(),
                chain.updatedAt().toEpochMilli());
    }

    /**
     * The downstream definition's name when this tenant can read it - an intra-tenant chain. A grant-based
     * chain points at another tenant's definition, which this store must not read; that name arrives with the
     * authorized projection rather than from a lookup here.
     */
    private String downstreamPipelineName(UUID reader, PipelineChainEvent event) {
        return definitions
                .findDefinition(reader, event.downstreamDefinitionId())
                .map(PipelineDefinition::name)
                .orElse(null);
    }

    private ChainEventView eventView(PipelineChainEvent event, UUID reader) {
        return new ChainEventView(
                event.id(),
                event.chainTriggerId(),
                event.upstreamRunId(),
                event.upstreamDefinitionId(),
                event.downstreamDefinitionId(),
                downstreamPipelineName(reader, event),
                event.upstreamStatus(),
                event.onStatus(),
                event.state(),
                event.reason(),
                event.downstreamRunId(),
                event.attempts(),
                event.nextAttemptAt() == null ? null : event.nextAttemptAt().toEpochMilli(),
                event.createdAt().toEpochMilli(),
                event.updatedAt().toEpochMilli());
    }

    public record SaveChain(
            String downstreamDefinitionId,
            Integer downstreamDefinitionVersion,
            Map<String, String> parameterMapping,
            PipelineChainTrigger.OnStatus onStatus,
            String whenExpression,
            PipelineChainTrigger.OnBusy onBusy,
            Integer queueTtlSeconds,
            Boolean enabled,
            String grantId) {}

    public record ChainView(
            UUID id,
            UUID upstreamDefinitionId,
            UUID downstreamDefinitionId,
            Integer downstreamDefinitionVersion,
            Map<String, String> parameterMapping,
            PipelineChainTrigger.OnStatus onStatus,
            String whenExpression,
            PipelineChainTrigger.OnBusy onBusy,
            int queueTtlSeconds,
            UUID grantId,
            boolean enabled,
            long createdAtEpochMillis,
            long updatedAtEpochMillis) {}
}

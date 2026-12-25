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

import com.lightningpom.ai.controlplane.kb.KbService;
import com.lightningpom.ai.core.kb.KbSourceType;
import com.lightningpom.core.kb.KbDatasetStatus;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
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

/** The tenant's knowledge base: datasets, document ingestion and the three retrieval modes. */
@RestController
@RequestMapping("/api/v1/kb")
public class KbController {

    private final KbService kb;

    public KbController(KbService kb) {
        this.kb = kb;
    }

    @GetMapping("/datasets")
    public List<KbService.DatasetView> datasets(
            @AuthenticationPrincipal Principal caller, @RequestParam(required = false) String status) {
        return kb.datasets(caller, status == null || status.isBlank() ? null : KbDatasetStatus.valueOf(status));
    }

    @PostMapping("/datasets")
    @ResponseStatus(HttpStatus.CREATED)
    public KbService.DatasetView createDataset(
            @AuthenticationPrincipal Principal caller, @RequestBody KbService.DatasetBody request) {
        return kb.createDataset(caller, request);
    }

    @PutMapping("/datasets/{id}")
    public KbService.DatasetView updateDataset(
            @AuthenticationPrincipal Principal caller,
            @PathVariable UUID id,
            @RequestBody KbService.DatasetBody request) {
        return kb.updateDataset(caller, id, request);
    }

    @DeleteMapping("/datasets/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void archiveDataset(@AuthenticationPrincipal Principal caller, @PathVariable UUID id) {
        kb.archiveDataset(caller, id);
    }

    @GetMapping("/documents")
    public PageResult<KbService.DocumentView> documents(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(required = false) Integer current,
            @RequestParam(required = false) Integer size,
            @RequestParam(required = false) UUID datasetId) {
        return kb.page(caller, PageRequest.of(current, size), datasetId);
    }

    @GetMapping("/documents/{id}/chunks")
    public List<KbService.ChunkView> chunks(@AuthenticationPrincipal Principal caller, @PathVariable UUID id) {
        return kb.chunks(caller, id);
    }

    @PostMapping("/documents")
    @ResponseStatus(HttpStatus.CREATED)
    public KbService.DocumentView ingest(@AuthenticationPrincipal Principal caller, @RequestBody Ingest request) {
        return kb.ingest(
                caller,
                request.datasetId(),
                request.title(),
                KbSourceType.valueOf(request.sourceType()),
                request.sourceRef(),
                request.content());
    }

    @DeleteMapping("/documents/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal Principal caller, @PathVariable UUID id) {
        kb.delete(caller, id);
    }

    @PostMapping("/search")
    public KbService.SearchView search(@AuthenticationPrincipal Principal caller, @RequestBody Search request) {
        return kb.search(
                caller, request.query(), KbService.Mode.valueOf(request.mode()), request.topK(), request.datasetId());
    }

    public record Ingest(UUID datasetId, String title, String sourceType, String sourceRef, String content) {}

    public record Search(String query, String mode, int topK, UUID datasetId) {}
}

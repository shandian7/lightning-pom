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

import static com.lightningpom.pipeline.controlplane.pipeline.view.PipelineRunViews.*;

import com.lightningpom.core.Uuids;
import com.lightningpom.core.security.Principal;
import com.lightningpom.pipeline.controlplane.pipeline.PipelineArtifactService;
import com.lightningpom.pipeline.controlplane.pipeline.PipelineFiles;
import com.lightningpom.pipeline.controlplane.pipeline.view.PipelineRunViewAssembler;
import com.lightningpom.pipeline.core.pipeline.PipelineArtifactIndex;
import com.lightningpom.pipeline.core.usecase.ViewPipelineUseCase;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/** Run artifact listing, manifest pages and downloads, split from PipelineRunController to keep it a router. */
@RestController
@RequestMapping("/api/v1/pipeline-runs")
@ConditionalOnProperty(name = "lightningpom.pipeline.enabled", havingValue = "true", matchIfMissing = true)
public class PipelineArtifactController {

    private final ViewPipelineUseCase view;
    private final PipelineRunViewAssembler views;
    private final PipelineArtifactService artifacts;
    private final PipelineFiles files;
    private final Clock clock;

    public PipelineArtifactController(
            ViewPipelineUseCase view,
            PipelineRunViewAssembler views,
            PipelineArtifactService artifacts,
            PipelineFiles files,
            Clock clock) {
        this.view = view;
        this.views = views;
        this.artifacts = artifacts;
        this.files = files;
        this.clock = clock;
    }

    @GetMapping("/{runId}/artifacts")
    public List<PipelineArtifactView> artifacts(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String runId,
            @RequestParam(name = "stageRunId", required = false) UUID stageRunId,
            @RequestParam(name = "attempt", required = false) Integer attempt) {
        return views.artifacts(
                view.artifacts(caller, caller.tenant(), Uuids.repository(runId), stageRunId, attempt, clock.instant()),
                clock.instant());
    }

    @GetMapping("/{runId}/artifacts/{artifactId}/manifest")
    public PipelineManifestView manifest(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String runId,
            @PathVariable String artifactId,
            @RequestParam(name = "afterPath", required = false) String afterPath,
            @RequestParam(name = "limit", defaultValue = "100") int limit)
            throws IOException {
        PipelineArtifactIndex index = view.artifact(
                caller, caller.tenant(), Uuids.repository(runId), Uuids.repository(artifactId), clock.instant());
        PipelineArtifactService.ManifestPage page = artifacts.manifest(index, afterPath, limit);
        return views.manifest(page);
    }

    @GetMapping("/{runId}/artifacts/{artifactId}/download")
    public ResponseEntity<StreamingResponseBody> download(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String runId,
            @PathVariable String artifactId,
            @RequestParam(name = "path") String path)
            throws IOException {
        PipelineArtifactIndex index = view.artifact(
                caller, caller.tenant(), Uuids.repository(runId), Uuids.repository(artifactId), clock.instant());
        PipelineArtifactService.Download download = artifacts.download(index, path);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_OCTET_STREAM);
        headers.setContentLength(download.sizeBytes());
        headers.setContentDisposition(
                ContentDisposition.attachment().filename(download.name()).build());
        StreamingResponseBody body = output -> {
            try (InputStream input = Files.newInputStream(download.file())) {
                input.transferTo(output);
            } finally {
                files.cleanup(download.file());
            }
        };
        return ResponseEntity.ok().headers(headers).body(body);
    }
}

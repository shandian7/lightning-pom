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
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.usecase.CreateBuildConfigUseCase;
import com.lightningpom.pipeline.core.usecase.DeleteBuildConfigUseCase;
import com.lightningpom.pipeline.core.usecase.ListBuildConfigsUseCase;
import com.lightningpom.pipeline.core.usecase.UpdateBuildConfigUseCase;
import java.time.Clock;
import java.time.Instant;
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

/**
 * The tenant's build configurations.
 *
 * <p>The update carries the {@code updatedAt} the caller read, and a lost race answers 409 - the same
 * optimistic shape the script editor uses, because two operators editing one configuration is the same
 * situation with the same answer.
 */
@RestController
@RequestMapping("/api/v1/build-configs")
public class BuildConfigController {

    private final CreateBuildConfigUseCase create;
    private final ListBuildConfigsUseCase list;
    private final UpdateBuildConfigUseCase update;
    private final DeleteBuildConfigUseCase delete;
    private final Clock clock;

    public BuildConfigController(
            CreateBuildConfigUseCase create,
            ListBuildConfigsUseCase list,
            UpdateBuildConfigUseCase update,
            DeleteBuildConfigUseCase delete,
            Clock clock) {
        this.create = create;
        this.list = list;
        this.update = update;
        this.delete = delete;
        this.clock = clock;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ConfigView create(@AuthenticationPrincipal Principal caller, @RequestBody SaveConfig body) {
        return view(create.create(
                caller,
                caller.tenant(),
                body.name(),
                Uuids.repository(body.repositoryId()),
                body.branch(),
                body.buildCommand(),
                body.type(),
                body.dockerfile(),
                body.imageTag(),
                body.artifactPaths(),
                body.retentionDays(),
                body.scheduleCron(),
                Boolean.TRUE.equals(body.newCommitOnly()),
                clock.instant()));
    }

    @GetMapping
    public PageResult<ConfigView> list(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size,
            @RequestParam(name = "q", required = false) String query) {
        return list.page(caller, caller.tenant(), query, PageRequest.of(current, size))
                .map(BuildConfigController::view);
    }

    @PutMapping("/{id}")
    public ConfigView update(
            @AuthenticationPrincipal Principal caller, @PathVariable String id, @RequestBody SaveConfig body) {
        return view(update.update(
                caller,
                caller.tenant(),
                Uuids.repository(id),
                body.name(),
                Uuids.repository(body.repositoryId()),
                body.branch(),
                body.buildCommand(),
                body.type(),
                body.dockerfile(),
                body.imageTag(),
                body.artifactPaths(),
                body.retentionDays(),
                body.scheduleCron(),
                Boolean.TRUE.equals(body.newCommitOnly()),
                Instant.ofEpochMilli(body.updatedAtEpochMillis()),
                clock.instant()));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal Principal caller, @PathVariable String id) {
        delete.delete(caller, caller.tenant(), Uuids.repository(id), clock.instant());
    }

    private static ConfigView view(BuildConfig config) {
        return new ConfigView(
                config.id(),
                config.name(),
                config.type().name(),
                config.repositoryId(),
                config.branch(),
                config.buildCommand(),
                config.dockerfile(),
                config.imageTag(),
                config.artifactPaths(),
                config.retentionDays(),
                config.scheduleCron(),
                config.newCommitOnly(),
                config.updatedAt().toEpochMilli());
    }

    /** The name, reference and command an operator writes; the rest of the row is this build's bookkeeping. */
    public record SaveConfig(
            String name,
            String repositoryId,
            String branch,
            String buildCommand,
            String type,
            String dockerfile,
            String imageTag,
            List<String> artifactPaths,
            Integer retentionDays,
            String scheduleCron,
            Boolean newCommitOnly,
            Long updatedAtEpochMillis) {

        /** The pre-skip request shape callers (and tests) still use. */
        public SaveConfig(
                String name,
                String repositoryId,
                String branch,
                String buildCommand,
                String type,
                String dockerfile,
                String imageTag,
                List<String> artifactPaths,
                Integer retentionDays,
                String scheduleCron,
                Long updatedAtEpochMillis) {
            this(
                    name,
                    repositoryId,
                    branch,
                    buildCommand,
                    type,
                    dockerfile,
                    imageTag,
                    artifactPaths,
                    retentionDays,
                    scheduleCron,
                    null,
                    updatedAtEpochMillis);
        }

        /** The pre-cron request shape callers (and tests) still use. */
        public SaveConfig(
                String name,
                String repositoryId,
                String branch,
                String buildCommand,
                String type,
                String dockerfile,
                String imageTag,
                List<String> artifactPaths,
                Integer retentionDays,
                Long updatedAtEpochMillis) {
            this(
                    name,
                    repositoryId,
                    branch,
                    buildCommand,
                    type,
                    dockerfile,
                    imageTag,
                    artifactPaths,
                    retentionDays,
                    null,
                    null,
                    updatedAtEpochMillis);
        }
    }

    public record ConfigView(
            UUID id,
            String name,
            String type,
            UUID repositoryId,
            String branch,
            String buildCommand,
            String dockerfile,
            String imageTag,
            List<String> artifactPaths,
            int retentionDays,
            String scheduleCron,
            boolean newCommitOnly,
            long updatedAtEpochMillis) {}
}

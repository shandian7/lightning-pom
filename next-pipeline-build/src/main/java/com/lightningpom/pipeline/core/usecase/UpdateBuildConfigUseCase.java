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
package com.lightningpom.pipeline.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.build.BuildConfigNotFoundException;
import com.lightningpom.core.build.BuildScheduleStore;
import com.lightningpom.core.build.BuildType;
import com.lightningpom.core.build.CronSchedule;
import com.lightningpom.core.build.GitRepositoryNotFoundException;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

/**
 * Edits one build configuration, with the script store's optimistic snapshot: the update lands only when
 * the row still carries the {@code expectedUpdatedAt} the caller read, so two operators editing one
 * configuration answer one conflict instead of silently overwriting each other. The repository reference is
 * re-checked for the same reason the create checks it.
 */
public final class UpdateBuildConfigUseCase {

    public static final Action ACTION = Action.MANAGE_BUILDS;

    public static final String VERB = "build.config.update";

    private final BuildConfigStore configs;
    private final GitRepositoryStore repositories;
    private final BuildScheduleStore schedules;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public UpdateBuildConfigUseCase(
            BuildConfigStore configs, GitRepositoryStore repositories, AuditRecorder audit, UnitOfWork unitOfWork) {
        this(configs, repositories, null, audit, unitOfWork);
    }

    public UpdateBuildConfigUseCase(
            BuildConfigStore configs,
            GitRepositoryStore repositories,
            BuildScheduleStore schedules,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        this.configs = configs;
        this.repositories = repositories;
        this.schedules = schedules;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    /** A shell build, the shape every configuration had before container builds existed. */
    public BuildConfig update(
            Principal caller,
            TenantId tenant,
            UUID id,
            String name,
            UUID repositoryId,
            String branch,
            String buildCommand,
            List<String> artifactPaths,
            int retentionDays,
            Instant expectedUpdatedAt,
            Instant now) {
        return update(
                caller,
                tenant,
                id,
                name,
                repositoryId,
                branch,
                buildCommand,
                BuildType.SHELL.name(),
                null,
                null,
                artifactPaths,
                retentionDays,
                expectedUpdatedAt,
                now);
    }

    public BuildConfig update(
            Principal caller,
            TenantId tenant,
            UUID id,
            String name,
            UUID repositoryId,
            String branch,
            String buildCommand,
            String type,
            String dockerfile,
            String imageTag,
            List<String> artifactPaths,
            int retentionDays,
            Instant expectedUpdatedAt,
            Instant now) {
        return update(
                caller,
                tenant,
                id,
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
                expectedUpdatedAt,
                now);
    }

    public BuildConfig update(
            Principal caller,
            TenantId tenant,
            UUID id,
            String name,
            UUID repositoryId,
            String branch,
            String buildCommand,
            String type,
            String dockerfile,
            String imageTag,
            List<String> artifactPaths,
            int retentionDays,
            String scheduleCron,
            Instant expectedUpdatedAt,
            Instant now) {
        return update(
                caller,
                tenant,
                id,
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
                false,
                expectedUpdatedAt,
                now);
    }

    public BuildConfig update(
            Principal caller,
            TenantId tenant,
            UUID id,
            String name,
            UUID repositoryId,
            String branch,
            String buildCommand,
            String type,
            String dockerfile,
            String imageTag,
            List<String> artifactPaths,
            int retentionDays,
            String scheduleCron,
            boolean newCommitOnly,
            Instant expectedUpdatedAt,
            Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        BuildConfig current = configs.find(tenant, id)
                .orElseThrow(
                        () -> new BuildConfigNotFoundException("no build configuration " + id + " in this tenant"));
        RoleBasedAuthorizer.requireRow(
                caller, ACTION, ResourceType.BUILD_CONFIG, tenant, current.id(), current.createdBy());
        var repository = repositories
                .find(tenant, repositoryId)
                .orElseThrow(
                        () -> new GitRepositoryNotFoundException("no repository " + repositoryId + " in this tenant"));
        RoleBasedAuthorizer.requireRow(
                caller,
                Action.READ_BUILDS,
                ResourceType.GIT_REPOSITORY,
                tenant,
                repository.id(),
                repository.createdBy());
        BuildConfig updated = new BuildConfig(
                current.id(),
                tenant,
                name,
                repositoryId,
                branch,
                buildCommand,
                BuildType.of(type),
                dockerfile,
                imageTag,
                artifactPaths,
                retentionDays,
                current.createdAt(),
                current.createdBy(),
                now,
                caller.id(),
                scheduleCron,
                newCommitOnly);
        if (!configs.update(updated, expectedUpdatedAt)) {
            throw new IllegalStateException("another edit landed first; re-read and try again");
        }

        if (schedules != null) {
            if (scheduleCron == null || scheduleCron.isBlank()) {
                schedules.delete(tenant, updated.id());
            } else {
                schedules.upsert(
                        tenant,
                        updated.id(),
                        scheduleCron,
                        CronSchedule.parse(scheduleCron).nextAfter(now, ZoneId.systemDefault()));
            }
        }

        String detail = AuditDetails.of("name", updated.name(), "branch", updated.branch());
        unitOfWork.run(() -> audit.append(
                AuditEvent.of(tenant, caller.id(), VERB, AuditTargets.CONFIG + updated.id(), detail, now)));
        return updated;
    }
}

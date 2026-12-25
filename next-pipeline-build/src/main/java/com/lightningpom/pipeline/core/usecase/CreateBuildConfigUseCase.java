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
 * Records one build configuration.
 *
 * <p>The repository reference is checked here, at the boundary: a configuration that names a repository the
 * tenant has not recorded would run nothing and audit a lie. Operators and owners may write configurations -
 * unlike the credential rows, a configuration names no secret of its own; the secret it reaches through the
 * repository row stays owner-governed at that row's own door.
 */
public final class CreateBuildConfigUseCase {

    public static final Action ACTION = Action.MANAGE_BUILDS;

    public static final String VERB = "build.config.create";

    private final BuildConfigStore configs;
    private final GitRepositoryStore repositories;
    private final BuildScheduleStore schedules;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public CreateBuildConfigUseCase(
            BuildConfigStore configs, GitRepositoryStore repositories, AuditRecorder audit, UnitOfWork unitOfWork) {
        this(configs, repositories, null, audit, unitOfWork);
    }

    public CreateBuildConfigUseCase(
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
    public BuildConfig create(
            Principal caller,
            TenantId tenant,
            String name,
            UUID repositoryId,
            String branch,
            String buildCommand,
            List<String> artifactPaths,
            int retentionDays,
            Instant now) {
        return create(
                caller,
                tenant,
                name,
                repositoryId,
                branch,
                buildCommand,
                BuildType.SHELL.name(),
                null,
                null,
                artifactPaths,
                retentionDays,
                now);
    }

    public BuildConfig create(
            Principal caller,
            TenantId tenant,
            String name,
            UUID repositoryId,
            String branch,
            String buildCommand,
            String type,
            String dockerfile,
            String imageTag,
            List<String> artifactPaths,
            int retentionDays,
            Instant now) {
        return create(
                caller,
                tenant,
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
                now);
    }

    public BuildConfig create(
            Principal caller,
            TenantId tenant,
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
            Instant now) {
        return create(
                caller,
                tenant,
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
                now);
    }

    public BuildConfig create(
            Principal caller,
            TenantId tenant,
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
            Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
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
        BuildConfig config = new BuildConfig(
                UUID.randomUUID(),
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
                now,
                caller.id(),
                now,
                caller.id(),
                scheduleCron,
                newCommitOnly);
        configs.create(config);
        if (scheduleCron != null && !scheduleCron.isBlank() && schedules != null) {
            schedules.upsert(
                    tenant,
                    config.id(),
                    scheduleCron,
                    CronSchedule.parse(scheduleCron).nextAfter(now, ZoneId.systemDefault()));
        }

        String detail = AuditDetails.of(
                "name", config.name(),
                "repository", config.repositoryId().toString(),
                "branch", config.branch());
        unitOfWork.run(() ->
                audit.append(AuditEvent.of(tenant, caller.id(), VERB, AuditTargets.CONFIG + config.id(), detail, now)));
        return config;
    }
}

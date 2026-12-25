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
package com.lightningpom.pipeline.core.build;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildConfigAudit;
import com.lightningpom.core.build.BuildConfigIdentity;
import com.lightningpom.core.build.BuildConfigRecipe;
import com.lightningpom.core.build.BuildConfigTrigger;
import com.lightningpom.core.build.BuildContract;
import com.lightningpom.core.build.BuildType;
import com.lightningpom.core.build.CronSchedule;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * One named build a tenant can run: which repository, which ref, what to execute and what to collect.
 *
 * <p>The command is stored as written - variable expansion happens at run time and reuses the script
 * library's layer (the build contract): what is stored is what an operator reviewed,
 * not a half-rendered template. Artifact paths are declared, not discovered: the packaging step
 * collects exactly these, so a build that writes elsewhere answers "nothing to ship" instead of guessing.
 *
 * <p>Refs are plain names ("main", "v1.2.0", "release/1.x") - the clone pins a branch or tag by name and
 * never by a raw SHA, so the record answers "what does this build track" rather than "what did it once
 * build".
 *
 * <p>{@code newCommitOnly} is the automatic triggers' filter: a webhook or cron start compares the branch head
 * with the commit the last successful run built and answers {@code UP_TO_DATE} instead of building again. A
 * manual start always builds - an operator asking for a run is not a timer to be suppressed.
 */
@SuppressWarnings("PMD.ExcessiveParameterList")
public record BuildConfig(
        BuildConfigIdentity identity, BuildConfigRecipe recipe, BuildConfigTrigger trigger, BuildConfigAudit audit) {

    public static final int MAX_NAME_CHARS = 64;
    public static final int MAX_BRANCH_CHARS = 128;
    /** The same ceiling the script body takes: a build is a longer program, not an unbounded one. */
    public static final int MAX_COMMAND_CHARS = 65_536;

    public static final int MAX_ARTIFACT_PATHS = BuildContract.MAX_ARTIFACT_PATHS;
    public static final int MAX_ARTIFACT_PATH_CHARS = BuildContract.MAX_ARTIFACT_PATH_CHARS;
    public static final int MAX_RETENTION_DAYS = BuildContract.MAX_RETENTION_DAYS;
    public static final int MAX_DOCKERFILE_CHARS = 256;
    public static final int MAX_IMAGE_TAG_CHARS = 255;

    /** The Dockerfile a container build reads when the configuration does not name one. */
    public static final String DEFAULT_DOCKERFILE = "Dockerfile";

    /**
     * The shape every row had before container builds existed: a shell build, no Dockerfile, no tag. Kept as a
     * constructor so a caller that has nothing to say about the type says nothing rather than "SHELL" twice.
     */
    public BuildConfig(
            UUID id,
            TenantId tenant,
            String name,
            UUID repositoryId,
            String branch,
            String buildCommand,
            List<String> artifactPaths,
            int retentionDays,
            Instant createdAt,
            String createdBy,
            Instant updatedAt,
            String updatedBy) {
        this(
                id,
                tenant,
                name,
                repositoryId,
                branch,
                buildCommand,
                BuildType.SHELL,
                null,
                null,
                artifactPaths,
                retentionDays,
                createdAt,
                createdBy,
                updatedAt,
                updatedBy,
                null);
    }

    /** The legacy shell shape plus a timer: no type, Dockerfile or image tag to repeat. */
    public BuildConfig(
            UUID id,
            TenantId tenant,
            String name,
            UUID repositoryId,
            String branch,
            String buildCommand,
            List<String> artifactPaths,
            int retentionDays,
            Instant createdAt,
            String createdBy,
            Instant updatedAt,
            String updatedBy,
            String scheduleCron) {
        this(
                id,
                tenant,
                name,
                repositoryId,
                branch,
                buildCommand,
                BuildType.SHELL,
                null,
                null,
                artifactPaths,
                retentionDays,
                createdAt,
                createdBy,
                updatedAt,
                updatedBy,
                scheduleCron);
    }

    /** The pre-cron constructor every existing caller still uses: a configuration with no timer. */
    public BuildConfig(
            UUID id,
            TenantId tenant,
            String name,
            UUID repositoryId,
            String branch,
            String buildCommand,
            BuildType type,
            String dockerfile,
            String imageTag,
            List<String> artifactPaths,
            int retentionDays,
            Instant createdAt,
            String createdBy,
            Instant updatedAt,
            String updatedBy) {
        this(
                id,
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
                createdAt,
                createdBy,
                updatedAt,
                updatedBy,
                null);
    }

    /** The pre-skip constructor: a timer without the "only a new commit builds" filter. */
    public BuildConfig(
            UUID id,
            TenantId tenant,
            String name,
            UUID repositoryId,
            String branch,
            String buildCommand,
            BuildType type,
            String dockerfile,
            String imageTag,
            List<String> artifactPaths,
            int retentionDays,
            Instant createdAt,
            String createdBy,
            Instant updatedAt,
            String updatedBy,
            String scheduleCron) {
        this(
                id,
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
                createdAt,
                createdBy,
                updatedAt,
                updatedBy,
                scheduleCron,
                false);
    }

    public BuildConfig {
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(recipe, "recipe");
        Objects.requireNonNull(trigger, "trigger");
        Objects.requireNonNull(audit, "audit");
        Objects.requireNonNull(identity.id(), "id");
        Objects.requireNonNull(identity.tenant(), "tenant");
        String name = BuildConfigValidation.requireText(identity.name(), "name", MAX_NAME_CHARS);
        Objects.requireNonNull(identity.repositoryId(), "repositoryId");
        String branch = BuildConfigValidation.requireRef(identity.branch(), "branch", MAX_BRANCH_CHARS);
        identity = new BuildConfigIdentity(identity.id(), identity.tenant(), name, identity.repositoryId(), branch);
        Objects.requireNonNull(recipe.type(), "type");
        String buildCommand = recipe.buildCommand();
        String dockerfile = recipe.dockerfile();
        String imageTag = recipe.imageTag();
        if (recipe.type() == BuildType.DOCKER) {
            // A context build still reads the repository's Dockerfile, so the command is not part of it; the
            // tag is, because that is the name everything downstream uses.
            if (buildCommand != null && buildCommand.length() > MAX_COMMAND_CHARS) {
                throw new IllegalArgumentException("a build command is at most " + MAX_COMMAND_CHARS
                        + " characters, got " + buildCommand.length());
            }
            dockerfile = BuildConfigValidation.requireDockerfile(dockerfile);
            imageTag = BuildConfigValidation.requireImageTag(imageTag);
        } else {
            if (buildCommand == null || buildCommand.isBlank()) {
                throw new IllegalArgumentException("a shell build needs a command");
            }
            if (buildCommand.length() > MAX_COMMAND_CHARS) {
                throw new IllegalArgumentException("a build command is at most " + MAX_COMMAND_CHARS
                        + " characters, got " + buildCommand.length());
            }
            if ((dockerfile != null && !dockerfile.isBlank()) || (imageTag != null && !imageTag.isBlank())) {
                throw new IllegalArgumentException(
                        "a shell build has no Dockerfile and no image tag; set type to DOCKER to use them");
            }
            dockerfile = null;
            imageTag = null;
        }
        List<String> artifactPaths = BuildConfigValidation.requireArtifactPaths(recipe.artifactPaths());
        if (recipe.retentionDays() < 1 || recipe.retentionDays() > MAX_RETENTION_DAYS) {
            throw new IllegalArgumentException(
                    "retention days must be between 1 and " + MAX_RETENTION_DAYS + ", got " + recipe.retentionDays());
        }
        recipe = new BuildConfigRecipe(
                recipe.type(), buildCommand, dockerfile, imageTag, artifactPaths, recipe.retentionDays());
        Objects.requireNonNull(audit.createdAt(), "createdAt");
        Objects.requireNonNull(audit.createdBy(), "createdBy");
        Objects.requireNonNull(audit.updatedAt(), "updatedAt");
        Objects.requireNonNull(audit.updatedBy(), "updatedBy");
        String scheduleCron =
                trigger.scheduleCron() == null || trigger.scheduleCron().isBlank()
                        ? null
                        : trigger.scheduleCron().trim();
        if (scheduleCron != null) {
            CronSchedule.parse(scheduleCron);
        }
        trigger = new BuildConfigTrigger(scheduleCron, trigger.newCommitOnly());
    }

    public BuildConfig(
            UUID id,
            TenantId tenant,
            String name,
            UUID repositoryId,
            String branch,
            String buildCommand,
            BuildType type,
            String dockerfile,
            String imageTag,
            List<String> artifactPaths,
            int retentionDays,
            Instant createdAt,
            String createdBy,
            Instant updatedAt,
            String updatedBy,
            String scheduleCron,
            boolean newCommitOnly) {
        this(
                new BuildConfigIdentity(id, tenant, name, repositoryId, branch),
                new BuildConfigRecipe(type, buildCommand, dockerfile, imageTag, artifactPaths, retentionDays),
                new BuildConfigTrigger(scheduleCron, newCommitOnly),
                new BuildConfigAudit(createdAt, createdBy, updatedAt, updatedBy));
    }

    public UUID id() {
        return identity.id();
    }

    public TenantId tenant() {
        return identity.tenant();
    }

    public String name() {
        return identity.name();
    }

    public UUID repositoryId() {
        return identity.repositoryId();
    }

    public String branch() {
        return identity.branch();
    }

    public BuildType type() {
        return recipe.type();
    }

    public String buildCommand() {
        return recipe.buildCommand();
    }

    public String dockerfile() {
        return recipe.dockerfile();
    }

    public String imageTag() {
        return recipe.imageTag();
    }

    public List<String> artifactPaths() {
        return recipe.artifactPaths();
    }

    public int retentionDays() {
        return recipe.retentionDays();
    }

    public Instant createdAt() {
        return audit.createdAt();
    }

    public String createdBy() {
        return audit.createdBy();
    }

    public Instant updatedAt() {
        return audit.updatedAt();
    }

    public String updatedBy() {
        return audit.updatedBy();
    }

    public String scheduleCron() {
        return trigger.scheduleCron();
    }

    public boolean newCommitOnly() {
        return trigger.newCommitOnly();
    }

    @Override
    public String toString() {
        return "BuildConfig[id=" + identity.id() + ", name=" + identity.name() + "]";
    }
}

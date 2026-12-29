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
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.build.BuildType;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.build.RepositoryKind;
import com.lightningpom.core.docker.DockerRegistry;
import com.lightningpom.core.docker.DockerRegistryCipher;
import com.lightningpom.core.docker.DockerRegistryCredentials;
import com.lightningpom.core.docker.DockerRegistryNotFoundException;
import com.lightningpom.core.docker.DockerRegistryStore;
import com.lightningpom.core.port.BuildGateway;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildRunRecorder;
import com.lightningpom.protocol.BuildAuth;
import com.lightningpom.protocol.BuildOpen;
import com.lightningpom.protocol.DockerBuildOpen;
import com.lightningpom.protocol.DockerImageRef;
import com.lightningpom.protocol.DockerPullAuth;
import com.lightningpom.protocol.SvnBuildOpen;
import java.util.UUID;

/**
 * The frame-opening half of {@link StartBuildRunUseCase}: which container registry a push targets, which last
 * succeeded commit the runner compares after its clone, and the one protocol frame a build's shape selects.
 *
 * <p>The order around these calls is the use case's design - the push target and the baseline are resolved before
 * the run row exists, so a caller mistake cannot leave a queued run no machine was asked to run. This class only
 * owns the lookups and the frame assembly; it never writes rows or advances the run.
 */
final class BuildRunFrameOpener {

    private final BuildRunStore runs;
    private final DockerRegistryStore registries;
    private final DockerRegistryCipher registryCipher;
    private final BuildGateway gateway;

    BuildRunFrameOpener(
            BuildRunStore runs,
            DockerRegistryStore registries,
            DockerRegistryCipher registryCipher,
            BuildGateway gateway) {
        this.runs = runs;
        this.registries = registries;
        this.registryCipher = registryCipher;
        this.gateway = gateway;
    }

    /** Opens the one frame whose shape the repository protocol and the build type select. */
    @SuppressWarnings("PMD.ExcessiveParameterList")
    void openFrame(
            TenantId tenant,
            UUID runId,
            UUID configId,
            GitRepository repository,
            BuildConfig config,
            AgentRecord runner,
            BuildRun run,
            BuildAuth auth,
            String buildCommand,
            Baseline baseline,
            PushTarget push) {
        if (repository.kind() == RepositoryKind.SVN) {
            openSvnFrame(tenant, runId, configId, repository, config, runner, run, auth, buildCommand, baseline);
        } else if (config.type() == BuildType.DOCKER) {
            openDockerFrame(tenant, runId, configId, repository, config, runner, run, auth, baseline, push);
        } else {
            openShellFrame(tenant, runId, configId, repository, config, runner, run, auth, buildCommand, baseline);
        }
    }

    /** Assembles the SVN frame; the parameter list mirrors {@link SvnBuildOpen}'s own constructor. */
    @SuppressWarnings("PMD.ExcessiveParameterList")
    private void openSvnFrame(
            TenantId tenant,
            UUID runId,
            UUID configId,
            GitRepository repository,
            BuildConfig config,
            AgentRecord runner,
            BuildRun run,
            BuildAuth auth,
            String buildCommand,
            Baseline baseline) {
        String revision = config.branch().matches("HEAD|[0-9]{1,18}") ? config.branch() : null;
        SvnBuildOpen open = new SvnBuildOpen(
                runId.toString(),
                configId.toString(),
                run.buildNo(),
                repository.svnUrl(),
                revision,
                auth,
                buildCommand,
                SvnBuildOpen.DEFAULT_TIMEOUT_MILLIS,
                config.artifactPaths(),
                config.retentionDays(),
                baseline.revision(),
                repository.svnDepth(),
                repository.svnTrustAnchor());
        gateway.openSvn(runner, open, new BuildRunRecorder(runs, tenant, runId));
    }

    /** Assembles the container frame; the parameter list mirrors {@link DockerBuildOpen}'s own constructor. */
    @SuppressWarnings("PMD.ExcessiveParameterList")
    private void openDockerFrame(
            TenantId tenant,
            UUID runId,
            UUID configId,
            GitRepository repository,
            BuildConfig config,
            AgentRecord runner,
            BuildRun run,
            BuildAuth auth,
            Baseline baseline,
            PushTarget push) {
        DockerBuildOpen open = new DockerBuildOpen(
                runId.toString(),
                configId.toString(),
                run.buildNo(),
                repository.url(),
                config.branch(),
                auth,
                config.dockerfile(),
                config.imageTag(),
                DockerBuildOpen.DEFAULT_TIMEOUT_MILLIS,
                push == null ? null : push.host(),
                push == null ? null : push.auth(),
                baseline.commit(),
                config.artifactPaths(),
                config.retentionDays());
        gateway.openDocker(runner, open, new BuildRunRecorder(runs, tenant, runId));
    }

    /** Assembles the shell frame; the parameter list mirrors {@link BuildOpen}'s own constructor. */
    @SuppressWarnings("PMD.ExcessiveParameterList")
    private void openShellFrame(
            TenantId tenant,
            UUID runId,
            UUID configId,
            GitRepository repository,
            BuildConfig config,
            AgentRecord runner,
            BuildRun run,
            BuildAuth auth,
            String buildCommand,
            Baseline baseline) {
        BuildOpen open = new BuildOpen(
                runId.toString(),
                configId.toString(),
                run.buildNo(),
                repository.url(),
                config.branch(),
                auth,
                buildCommand,
                BuildOpen.DEFAULT_TIMEOUT_MILLIS,
                baseline.commit(),
                config.artifactPaths(),
                config.retentionDays());
        gateway.open(runner, open, new BuildRunRecorder(runs, tenant, runId));
    }

    /**
     * Resolves the registry a push targets, before the run row exists: a push whose registry cannot be found
     * would otherwise leave a queued run that no machine was ever asked to execute.
     */
    PushTarget resolvePushTarget(TenantId tenant, GitRepository repository, BuildConfig config) {
        if (repository.kind() != RepositoryKind.GIT) {
            throw new IllegalArgumentException("an SVN build cannot push a container image");
        }
        if (config.type() != BuildType.DOCKER) {
            throw new IllegalArgumentException("only a container build can be pushed");
        }
        String host = DockerImageRef.registryHost(config.imageTag());
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException(
                    "image tag " + config.imageTag() + " names no registry; a push needs a host in the tag");
        }
        DockerRegistry registry = registries
                .findByHost(tenant, host)
                .orElseThrow(
                        () -> new DockerRegistryNotFoundException("no registry for host " + host + " in this tenant"));
        DockerRegistryCredentials registryCredentials = registryCipher.open(registry.secret());
        return new PushTarget(host, new DockerPullAuth(registryCredentials.username(), registryCredentials.secret()));
    }

    /**
     * The last succeeded commit or revision the runner compares after its own clone. A git configuration carries a
     * commit, an SVN configuration a revision; anything else carries neither.
     */
    Baseline resolveBaseline(TenantId tenant, UUID configId, RepositoryKind kind) {
        if (kind == RepositoryKind.GIT) {
            return new Baseline(runs.findLastSucceededCommit(tenant, configId).orElse(null), null);
        }
        if (kind == RepositoryKind.SVN) {
            return new Baseline(
                    null, runs.findLastSucceededRevision(tenant, configId).orElse(null));
        }
        return Baseline.NONE;
    }

    record PushTarget(String host, DockerPullAuth auth) {}

    record Baseline(String commit, String revision) {
        static final Baseline NONE = new Baseline(null, null);
    }
}

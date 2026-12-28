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
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.build.BuildConfigNotFoundException;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.BuildRunStatus;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.build.BuildType;
import com.lightningpom.core.build.GitCredentials;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.build.GitRepositoryCipher;
import com.lightningpom.core.build.GitRepositoryNotFoundException;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.build.RepositoryKind;
import com.lightningpom.core.docker.DockerRegistry;
import com.lightningpom.core.docker.DockerRegistryCipher;
import com.lightningpom.core.docker.DockerRegistryCredentials;
import com.lightningpom.core.docker.DockerRegistryNotFoundException;
import com.lightningpom.core.docker.DockerRegistryStore;
import com.lightningpom.core.failure.Failures;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.observation.AuditGapSupport;
import com.lightningpom.core.port.BuildGateway;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.script.ScriptTemplate;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.variable.TenantVariableResolver;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.build.BuildRunRecorder;
import com.lightningpom.protocol.BuildAuth;
import com.lightningpom.protocol.BuildOpen;
import com.lightningpom.protocol.DockerBuildOpen;
import com.lightningpom.protocol.DockerImageRef;
import com.lightningpom.protocol.DockerPullAuth;
import com.lightningpom.protocol.SvnBuildOpen;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Starts one build: writes the run, asks a runner to execute it, and records the request in the audit chain.
 *
 * <p>The order is the design: the row is written before the frame, and the row is marked running before the
 * frame is sent. A deployment that dies between those steps leaves a {@code QUEUED} row - the truth, since no
 * machine was asked - rather than a run that pretends it started. A send that fails ends the run as
 * {@code RUNNER_UNREACHABLE} and answers the caller with the gateway's own refusal.
 *
 * <p>The credential is opened here, at the boundary, from the repository row's envelope; it travels in the
 * frame and is never written to the run row or the chain. The audit event names the configuration, the branch,
 * the run and the machine - the four facts an operator filters on, none of them a secret.
 *
 * <p>An automatic start (webhook or cron) of a configuration that asks to build only new commits carries the
 * last successful run's commit in the frame; the runner compares it after its own clone. A manual start always
 * carries none.
 *
 * <p>Operators and owners may start builds: running a configuration reaches the credential its repository row
 * holds, and that row carries its own owner-only door. The same company as writing the configuration.
 */
public final class StartBuildRunUseCase {

    private static final System.Logger LOG = System.getLogger(StartBuildRunUseCase.class.getName());

    public static final Action ACTION = Action.MANAGE_BUILDS;

    public static final String VERB = "build.run";

    /** The audit actor a webhook-triggered run records: the door, not a user who was never there. */
    public static final String HOOK_ACTOR_PREFIX = "build-hook:";

    /** The audit actor a cron-triggered run records; the timer is the door, not a user. */
    public static final String CRON_ACTOR_PREFIX = "build-cron:";

    /** The audit actor a bearer-token trigger records (P2#17): the door names itself, like hook and cron. */
    public static final String TRIGGER_ACTOR_PREFIX = "build-trigger:";

    private final BuildConfigStore configs;
    private final GitRepositoryStore repositories;
    private final GitRepositoryCipher cipher;
    private final DockerRegistryStore registries;
    private final DockerRegistryCipher registryCipher;
    private final BuildRunStore runs;
    private final BuildGateway gateway;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final AuditGapCounter auditGaps;
    private final TenantVariableResolver tenantVariables;

    public StartBuildRunUseCase(
            BuildConfigStore configs,
            GitRepositoryStore repositories,
            GitRepositoryCipher cipher,
            DockerRegistryStore registries,
            DockerRegistryCipher registryCipher,
            BuildRunStore runs,
            BuildGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        this(
                configs,
                repositories,
                cipher,
                registries,
                registryCipher,
                runs,
                gateway,
                audit,
                unitOfWork,
                auditGaps,
                TenantVariableResolver.NONE);
    }

    /**
     * The wired shape: the tenant's variables are merged into the build command before the frame leaves the
     * control plane. Expansion happens here, not on the runner, because a secret's plaintext must not
     * cross the process boundary; what the runner receives is the finished command.
     */
    public StartBuildRunUseCase(
            BuildConfigStore configs,
            GitRepositoryStore repositories,
            GitRepositoryCipher cipher,
            DockerRegistryStore registries,
            DockerRegistryCipher registryCipher,
            BuildRunStore runs,
            BuildGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps,
            TenantVariableResolver tenantVariables) {
        this.tenantVariables = tenantVariables;
        this.configs = configs;
        this.repositories = repositories;
        this.cipher = cipher;
        this.registries = registries;
        this.registryCipher = registryCipher;
        this.runs = runs;
        this.gateway = gateway;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.auditGaps = auditGaps;
    }

    /** A run that stops at the tag. */
    public BuildRun start(Principal caller, TenantId tenant, UUID configId, String requestedRunnerId, Instant now) {
        return start(caller, tenant, configId, requestedRunnerId, false, now);
    }

    public BuildRun start(
            Principal caller, TenantId tenant, UUID configId, String requestedRunnerId, boolean push, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        return begin(caller, caller.id(), tenant, configId, requestedRunnerId, push, false, now);
    }

    /**
     * A start that carries no operator: the webhook door has already authenticated the caller with the hook's
     * secret, so the chain records the door rather than inventing a user. The run is otherwise identical -
     * same row, same frame, same event - and the audit's actor says which door it came through. Automatic
     * starts honour the configuration's "only a new commit builds" filter; a manual start does not.
     */
    public BuildRun startFromHook(TenantId tenant, UUID configId, Instant now) {
        return begin(null, HOOK_ACTOR_PREFIX + configId, tenant, configId, null, false, true, now);
    }

    /** The cron scheduler's start: the same row, frame and event as any other start, actor names the timer. */
    public BuildRun startFromCron(TenantId tenant, UUID configId, Instant now) {
        return startFromCron(tenant, configId, now, now);
    }

    /**
     * Starts the scheduled occurrence whose fire time is {@code scheduledAt}.
     *
     * <p>The fire time is part of the actor string so a driver that dies after writing the run but before
     * advancing the schedule can recognise its own occurrence when the lease expires. The run's actor is
     * the durable idempotency key; the in-memory claim is only the short-lived mutual exclusion.
     */
    public BuildRun startFromCron(TenantId tenant, UUID configId, Instant scheduledAt, Instant now) {
        return begin(
                null,
                CRON_ACTOR_PREFIX + configId + ":" + scheduledAt.toEpochMilli(),
                tenant,
                configId,
                null,
                false,
                true,
                now);
    }

    /**
     * A bearer-token trigger's start (P2#17): same row, frame and event as the hook and the timer; only the
     * actor differs, and it names the trigger row so "which door ran this" survives in the chain.
     */
    public BuildRun startFromTrigger(TenantId tenant, UUID configId, UUID triggerId, Instant now) {
        return begin(null, TRIGGER_ACTOR_PREFIX + triggerId, tenant, configId, null, false, true, now);
    }

    private BuildRun begin(
            Principal caller,
            String actor,
            TenantId tenant,
            UUID configId,
            String requestedRunnerId,
            boolean push,
            boolean automatic,
            Instant now) {
        BuildConfig config = configs.find(tenant, configId)
                .orElseThrow(() ->
                        new BuildConfigNotFoundException("no build configuration " + configId + " in this tenant"));
        if (caller != null) {
            RoleBasedAuthorizer.requireRow(
                    caller, ACTION, ResourceType.BUILD_CONFIG, tenant, config.id(), config.createdBy());
        }
        GitRepository repository = repositories
                .find(tenant, config.repositoryId())
                .orElseThrow(() -> new GitRepositoryNotFoundException(
                        "no repository " + config.repositoryId() + " in this tenant"));
        if (caller != null) {
            RoleBasedAuthorizer.requireRow(
                    caller, ACTION, ResourceType.GIT_REPOSITORY, tenant, repository.id(), repository.createdBy());
        }
        GitCredentials credentials = cipher.open(repository.displaySecret());
        AgentRecord runner = gateway.chooseRunner(tenant, requestedRunnerId, repository.kind());

        // Resolved before the row exists: a push whose registry cannot be found would otherwise leave a queued
        // run that no machine was ever asked to execute.
        String pushHost = null;
        DockerPullAuth pushAuth = null;
        if (push) {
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
                    .orElseThrow(() ->
                            new DockerRegistryNotFoundException("no registry for host " + host + " in this tenant"));
            DockerRegistryCredentials registryCredentials = registryCipher.open(registry.secret());
            pushHost = host;
            pushAuth = new DockerPullAuth(registryCredentials.username(), registryCredentials.secret());
        }

        UUID runId = UUID.randomUUID();
        // The comparison happens on the runner, after its clone, so the control plane sends the commit it
        // already knows rather than reading the remote branch a second time. A manual start sends none: an
        // operator asking for a run is not a timer to be suppressed.
        if (repository.kind() == RepositoryKind.SVN) {
            if (config.type() != BuildType.SHELL) {
                throw new IllegalArgumentException("an SVN build is a shell build; container builds are git-only");
            }
        }
        String expectedCommit = repository.kind() == RepositoryKind.GIT && automatic && config.newCommitOnly()
                ? runs.findLastSucceededCommit(tenant, configId).orElse(null)
                : null;
        String expectedRevision = repository.kind() == RepositoryKind.SVN && automatic && config.newCommitOnly()
                ? runs.findLastSucceededRevision(tenant, configId).orElse(null)
                : null;
        // Expanded before the row exists: a command whose placeholders have no value is a caller mistake, and a
        // queued run that can never start would leave an operator reading "RUNNING" for a build nobody began.
        // A container build carries no command at all; only the shell and SVN shapes are rendered, and both go
        // through the same merge the script runner uses.
        String buildCommand = config.type() == BuildType.DOCKER
                ? config.buildCommand()
                : ScriptTemplate.render(config.buildCommand(), tenantVariables.values(tenant), Map.of());
        BuildRun run = runs.createQueued(tenant, runId, configId, runner.id(), actor, now);
        BuildAuth auth = new BuildAuth(credentials.username(), credentials.password(), credentials.privateKey());
        runs.markRunning(tenant, runId, now);
        try {
            // One of the three frames, never a hybrid: the configuration's type and the repository's protocol
            // are the only things that decide which facts the runner is given.
            if (repository.kind() == RepositoryKind.SVN) {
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
                        expectedRevision,
                        repository.svnDepth(),
                        repository.svnTrustAnchor());
                gateway.openSvn(runner, open, new BuildRunRecorder(runs, tenant, runId));
            } else if (config.type() == BuildType.DOCKER) {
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
                        pushHost,
                        pushAuth,
                        expectedCommit,
                        config.artifactPaths(),
                        config.retentionDays());
                gateway.openDocker(runner, open, new BuildRunRecorder(runs, tenant, runId));
            } else {
                BuildOpen open = new BuildOpen(
                        runId.toString(),
                        configId.toString(),
                        run.buildNo(),
                        repository.url(),
                        config.branch(),
                        auth,
                        buildCommand,
                        BuildOpen.DEFAULT_TIMEOUT_MILLIS,
                        expectedCommit,
                        config.artifactPaths(),
                        config.retentionDays());
                gateway.open(runner, open, new BuildRunRecorder(runs, tenant, runId));
            }
        } catch (RuntimeException e) {
            runs.finish(
                    tenant,
                    runId,
                    BuildRunStatus.FAILED,
                    null,
                    BuildRun.RUNNER_UNREACHABLE,
                    null,
                    false,
                    Instant.now());
            return Failures.rethrow(e);
        }

        String detail = AuditDetails.of(
                "name", config.name(),
                "branch", config.branch(),
                "runId", runId.toString(),
                "agent", runner.name());
        try {
            unitOfWork.run(
                    () -> audit.append(AuditEvent.of(tenant, actor, VERB, AuditTargets.RUN + runId, detail, now)));
        } catch (RuntimeException rolledBack) {
            // The machine was already asked; a rolled-back append is an event the chain cannot see. The same
            // structured tick and sentence DispatchCommandUseCase writes, for the same reason.
            AuditGapSupport.record(
                    auditGaps, LOG, "action=" + VERB + " runId=" + runId + " tenant=" + tenant, rolledBack);
        }
        return runs.find(tenant, runId).orElse(run);
    }
}

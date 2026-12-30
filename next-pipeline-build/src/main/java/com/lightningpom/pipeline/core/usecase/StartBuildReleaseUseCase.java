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

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.build.BuildConfigNotFoundException;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseBatchStatus;
import com.lightningpom.core.build.BuildReleaseStatus;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.BuildRunNotFoundException;
import com.lightningpom.core.build.BuildRunStatus;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.observation.AuditGapSupport;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.script.ScriptNotFoundException;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.pipeline.client.ScriptStore;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.build.BuildRelease;
import com.lightningpom.pipeline.core.build.BuildReleaseDriver;
import com.lightningpom.pipeline.core.build.BuildReleaseRefusedException;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Asks the platform to ship one succeeded run's artifacts to one or more managed agents.
 *
 * <p>The order is the design: every premise is checked before a row exists (the run belongs to this
 * configuration and succeeded, every target is a dispatchable machine, no target is named twice, the named
 * scripts are in this tenant), then the running batch, its target rows and the start event are written, then the
 * driver is handed the work. A refused request therefore leaves no row pretending a release began, and a
 * dispatch that dies leaves a {@code RUNNING} batch - the truth, since the machines were never asked.
 *
 * <p>The artifact root must have been collected by the run. This use case does not read it: the
 * manifest lives on the runner, and whether it is still there is a fact the second hop discovers. What it
 * does check is the run's terminal, because a release of anything else has nothing to ship.
 *
 * <p>The scripts are validated here rather than at execution so a typo answers 404 while the operator is
 * still looking at the form. Their failure later is the release's, not the request's.
 */
public final class StartBuildReleaseUseCase {

    private static final System.Logger LOG = System.getLogger(StartBuildReleaseUseCase.class.getName());

    public static final Action ACTION = Action.MANAGE_BUILDS;

    public static final String VERB = "build.release.start";

    private final BuildConfigStore configs;
    private final BuildRunStore runs;
    private final BuildReleaseStore releases;
    private final AgentStore agents;
    private final ScriptStore scripts;
    private final BuildReleaseDriver driver;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final AuditGapCounter auditGaps;

    public StartBuildReleaseUseCase(
            BuildConfigStore configs,
            BuildRunStore runs,
            BuildReleaseStore releases,
            AgentStore agents,
            ScriptStore scripts,
            BuildReleaseDriver driver,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        this.configs = configs;
        this.runs = runs;
        this.releases = releases;
        this.agents = agents;
        this.scripts = scripts;
        this.driver = Objects.requireNonNull(driver, "driver");
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.auditGaps = auditGaps;
    }

    /**
     * @param request where the artifacts should land and which scripts guard the landing
     * @throws BuildReleaseRefusedException when the run did not succeed or is already being released
     */
    public BuildReleaseBatch start(
            Principal caller, TenantId tenant, UUID configId, UUID runId, Request request, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        validateRequest(request);
        BuildConfig config = loadConfig(caller, tenant, configId);
        loadSucceededRun(tenant, configId, runId);
        requireScripts(tenant, request);

        UUID batchId = UUID.randomUUID();
        ReleaseTargets rows = buildTargets(caller, tenant, configId, runId, request, batchId, now);
        BuildReleaseBatch batch = createRunningBatch(tenant, configId, runId, request, batchId, rows, caller, now);
        appendStartAudit(
                caller, tenant, config, runId, rows.agentNames(), rows.targets().size(), batchId, now);
        driver.dispatch(batch, List.copyOf(rows.targets()), caller);
        return batch;
    }

    /** The shape checks that need no store: one target at least, the cap, both before any row exists. */
    private static void validateRequest(Request request) {
        if (request == null || request.targets() == null || request.targets().isEmpty()) {
            throw new IllegalArgumentException("a release needs at least one target");
        }
        if (request.targets().size() > BuildReleaseBatch.MAX_TARGETS) {
            throw new IllegalArgumentException("a release has at most " + BuildReleaseBatch.MAX_TARGETS
                    + " targets, got " + request.targets().size());
        }
    }

    private BuildConfig loadConfig(Principal caller, TenantId tenant, UUID configId) {
        BuildConfig config = configs.find(tenant, configId)
                .orElseThrow(() ->
                        new BuildConfigNotFoundException("no build configuration " + configId + " in this tenant"));
        RoleBasedAuthorizer.requireRow(
                caller, ACTION, ResourceType.BUILD_CONFIG, tenant, config.id(), config.createdBy());
        return config;
    }

    /** The run must belong to this configuration and have succeeded; anything else has nothing to ship. */
    private BuildRun loadSucceededRun(TenantId tenant, UUID configId, UUID runId) {
        BuildRun run = runs.find(tenant, runId)
                .filter(found -> found.configId().equals(configId))
                .orElseThrow(() -> new BuildRunNotFoundException(
                        "no run " + runId + " of configuration " + configId + " in this tenant"));
        if (run.status() != BuildRunStatus.SUCCEEDED) {
            throw new BuildReleaseRefusedException(
                    BuildReleaseRefusedException.Reason.NOT_SUCCEEDED,
                    "run " + runId + " is " + run.status() + "; only a succeeded run has artifacts to release");
        }
        return run;
    }

    /** The scripts are validated here rather than at execution so a typo answers 404 while the form is open. */
    private void requireScripts(TenantId tenant, Request request) {
        if (request.preScriptId() != null) {
            scripts.find(tenant, request.preScriptId())
                    .orElseThrow(() ->
                            new ScriptNotFoundException("no script " + request.preScriptId() + " for this tenant"));
        }
        if (request.postScriptId() != null) {
            scripts.find(tenant, request.postScriptId())
                    .orElseThrow(() ->
                            new ScriptNotFoundException("no script " + request.postScriptId() + " for this tenant"));
        }
    }

    /**
     * Every target becomes a running row, in the order named; the same agent root path may appear once per
     * release. The row id sequence follows the loop, unchanged.
     */
    private ReleaseTargets buildTargets(
            Principal caller, TenantId tenant, UUID configId, UUID runId, Request request, UUID batchId, Instant now) {
        Set<String> seen = new HashSet<>();
        List<BuildRelease> targets = new ArrayList<>(request.targets().size());
        List<String> agentNames = new ArrayList<>(request.targets().size());
        for (Target target : request.targets()) {
            if (target == null || target.targetAgentId() == null) {
                throw new IllegalArgumentException("every release target needs an agent id");
            }
            AgentId targetId = new AgentId(target.targetAgentId());
            RoleBasedAuthorizer.requireRow(caller, ACTION, ResourceType.AGENT, tenant, targetId.value(), null);
            AgentRecord agent = AgentScope.requireActive(agents, tenant, targetId);
            BuildRelease row = new BuildRelease(
                    UUID.randomUUID(),
                    batchId,
                    tenant,
                    configId,
                    runId,
                    BuildReleaseStatus.RUNNING,
                    agent.id(),
                    target.rootId(),
                    target.targetPath(),
                    target.replaceExisting(),
                    request.preScriptId(),
                    request.postScriptId(),
                    caller.id(),
                    now,
                    null,
                    null,
                    0,
                    0,
                    null,
                    null);
            String key = row.targetAgentId() + "\u0000" + row.rootId() + "\u0000" + row.targetPath();
            if (!seen.add(key)) {
                throw new IllegalArgumentException("target " + agent.name() + " " + row.rootId() + "/"
                        + row.targetPath() + " is named twice in one release");
            }
            targets.add(row);
            agentNames.add(agent.name());
        }
        return new ReleaseTargets(targets, agentNames);
    }

    /** The running batch plus its rows in one write; a lost claim refuses with whoever holds the run. */
    private BuildReleaseBatch createRunningBatch(
            TenantId tenant,
            UUID configId,
            UUID runId,
            Request request,
            UUID batchId,
            ReleaseTargets rows,
            Principal caller,
            Instant now) {
        BuildReleaseBatch batch = new BuildReleaseBatch(
                batchId,
                tenant,
                configId,
                runId,
                BuildReleaseBatchStatus.RUNNING,
                rows.targets().size(),
                0,
                0,
                request.preScriptId(),
                request.postScriptId(),
                caller.id(),
                now,
                null,
                0,
                0,
                null,
                null);
        boolean claimed = releases.createRunning(batch, rows.targets());
        if (!claimed) {
            String holder = releases.findRunningForRun(tenant, runId)
                    .map(other -> other.id().toString())
                    .orElse("another release");
            throw new BuildReleaseRefusedException(
                    BuildReleaseRefusedException.Reason.ALREADY_RUNNING,
                    "run " + runId + " already has release " + holder + " running");
        }
        return batch;
    }

    /** The start event travels inside the unit of work; a rolled-back append leaves the structured gap tick. */
    private void appendStartAudit(
            Principal caller,
            TenantId tenant,
            BuildConfig config,
            UUID runId,
            List<String> agentNames,
            int count,
            UUID batchId,
            Instant now) {
        String detail = AuditDetails.of(
                "name", config.name(),
                "runId", runId.toString(),
                "count", count,
                "agent", targetNames(agentNames));
        try {
            unitOfWork.run(() -> audit.append(
                    AuditEvent.of(tenant, caller.id(), VERB, AuditTargets.RELEASE + batchId, detail, now)));
        } catch (RuntimeException rolledBack) {
            // The rows exist and the work is about to start; a rolled-back append is an event the chain cannot
            // see. The same structured tick the other gateway-backed use cases write, for the same reason.
            AuditGapSupport.record(
                    auditGaps,
                    LOG,
                    "action=" + VERB + " releaseId=" + batchId + " runId=" + runId + " tenant=" + tenant,
                    rolledBack);
        }
    }

    /** The agent names in the start event, bounded so one long batch cannot fill the chain with a list. */
    private static String targetNames(List<String> targets) {
        StringBuilder names = new StringBuilder();
        for (String name : targets) {
            if (names.length() + name.length() + 1 > 128) {
                names.append(",...");
                break;
            }
            if (!names.isEmpty()) {
                names.append(',');
            }
            names.append(name);
        }
        return names.toString();
    }

    /**
     * Where one release should land and what should guard it.
     *
     * @param targetAgentId the managed machine; not a runner, which receives no files
     * @param rootId the file root the agent serves; the agent refuses an unknown id on the first push
     * @param targetPath a directory inside that root; the agent does not create it
     * @param replaceExisting whether an existing artifact file may be replaced
     */
    public record Target(UUID targetAgentId, String rootId, String targetPath, boolean replaceExisting) {}

    /**
     * The whole request: every target shares one run and one pair of scripts.
     *
     * @param targets one or more managed machines; the same place may not be named twice
     * @param preScriptId optional script run on every target before its first artifact lands
     * @param postScriptId optional script run on every target after its last artifact landed
     */
    public record Request(List<Target> targets, UUID preScriptId, UUID postScriptId) {}

    /** The assembled release rows and their agent names, in target order. */
    private record ReleaseTargets(List<BuildRelease> targets, List<String> agentNames) {}
}

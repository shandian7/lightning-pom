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
package com.lightningpom.pipeline.controlplane.pipeline;

import com.lightningpom.controlplane.session.PipelineProgressEvent;
import com.lightningpom.core.alert.AlertChannelCipher;
import com.lightningpom.core.alert.AlertChannelSender;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.port.BuildGateway;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.pipeline.client.CommandRunStore;
import com.lightningpom.pipeline.client.RunScriptUseCase;
import com.lightningpom.pipeline.client.ScriptStore;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import com.lightningpom.pipeline.core.pipeline.PipelineAdmissionStore;
import com.lightningpom.pipeline.core.pipeline.PipelineApprovalStore;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantArtifactLinkStore;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantRunLinkStore;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionRevisionStore;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.pipeline.core.pipeline.PipelineSubPipelineCallResolver;
import com.lightningpom.pipeline.core.pipeline.PipelineSubRunEventStore;
import com.lightningpom.pipeline.core.pipeline.PipelineValidator;
import com.lightningpom.pipeline.core.usecase.RunPipelineUseCase;
import com.lightningpom.pipeline.core.usecase.StartBuildReleaseUseCase;
import com.lightningpom.pipeline.core.usecase.StartBuildRunUseCase;
import com.lightningpom.platform.controlplane.config.StartupPhases;
import io.micrometer.observation.ObservationRegistry;
import java.time.Clock;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Persistent linear state machine: one short advancement per tick, never a thread sleeping for a whole run. */
@Component
@ConditionalOnProperty(name = "lightningpom.pipeline.enabled", havingValue = "true", matchIfMissing = true)
@Order(StartupPhases.PIPELINE)
public class PipelineExecutor implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(PipelineExecutor.class);
    private final PipelineStore store;
    private final UnitOfWork unitOfWork;
    private final Clock clock;
    private final PipelineLeaseManager leases;
    final PipelineStageRows rows;
    final PipelineRunVerdictService verdict;
    final PipelineRunFinalizer finalizer;
    private final PipelineCancelPlanner cancelPlanner;
    final PipelineStageLauncher launcher;
    final PipelineStageFinisher finisher;
    private final PipelineCancelApplier cancelApplier;
    private final RunAdmissionCoordinator admissionCoordinator;
    private final RunSnapshotLoader snapshotLoader;
    private final RunCancelConverger cancelConverger;
    final PipelineTickDriver tickDriver;
    private final PipelineLogSink logs;
    private final PipelineMetrics metrics;
    private final PipelineCancellationDispatcher cancellations;
    private final PipelineValidator validator;
    private final PipelineNotificationDispatcher notifications;
    private final PipelineStagePlanner planner;
    private final PipelineScriptFanoutDriver scriptFanouts;
    final PipelineStageDispatcher stageDispatcher;
    final PipelineGraphInstanceManager graphInstances;
    final PipelineSubPipelineCoordinator subPipelines;
    final PipelineGraphScheduler graphScheduler;
    private PipelineChainOutbox chainOutbox;
    private PipelineFeatures features = PipelineFeatures.disabled();
    private Duration expressionTimeout = Duration.ofMillis(100);
    private PipelineAdmissionStore admission;
    private int queueMaxDepth = 1000;

    @Autowired
    void configureGraph(
            PipelineFeatures features,
            @Value("${lightningpom.pipeline.expression.timeout-millis:100}") Duration expressionTimeout) {
        this.features = features == null ? PipelineFeatures.disabled() : features;
        this.expressionTimeout =
                expressionTimeout == null || expressionTimeout.isNegative() || expressionTimeout.isZero()
                        ? Duration.ofMillis(100)
                        : expressionTimeout;
    }

    @Autowired(required = false)
    void configureComposition(
            PipelineDefinitionRevisionStore revisionStore,
            PipelineSubRunEventStore subRunEvents,
            RunPipelineUseCase runPipelines) {
        subPipelines.configureComposition(revisionStore, subRunEvents, runPipelines);
    }

    @Autowired(required = false)
    void configureCrossTenant(
            PipelineSubPipelineCallResolver callResolver,
            PipelineCrossTenantRunLinkStore crossTenantRuns,
            PipelineCrossTenantArtifactLinkStore crossTenantArtifacts) {
        subPipelines.configureCrossTenant(callResolver, crossTenantRuns, crossTenantArtifacts);
    }

    @Autowired(required = false)
    void configureObservations(ObservationRegistry observations) {
        graphScheduler.configureObservations(observations);
    }

    @Autowired(required = false)
    void configureChains(PipelineChainOutbox chainOutbox) {
        this.chainOutbox = chainOutbox;
    }

    @Autowired(required = false)
    void configureAdmission(
            PipelineAdmissionStore admission,
            @Value("${lightningpom.pipeline.queue.aging-seconds:300}") Duration queueAging,
            @Value("${lightningpom.pipeline.queue.max-depth:1000}") int queueMaxDepth) {
        this.admission = admission;
        // @Value reads a bare "300" as 300 milliseconds; the planner treats any sub-second window as
        // unconfigured and falls back to its 300-second default (a zero window would divide by zero).
        Duration queueAging1 = queueAging == null || queueAging.isNegative() || queueAging.isZero()
                ? Duration.ofSeconds(300)
                : queueAging;
        this.queueMaxDepth = queueMaxDepth < 1 ? 1000 : queueMaxDepth;
        planner.configure(admission, queueAging1);
    }

    public PipelineExecutor(
            PipelineStore store,
            PipelineApprovalStore approvals,
            UnitOfWork unitOfWork,
            Clock clock,
            @Value("${lightningpom.pipeline.instance-id:${random.uuid}}") String instanceId,
            @Value("${lightningpom.pipeline.lease-seconds:90}") Duration lease,
            @Value("${lightningpom.pipeline.heartbeat-seconds:15}") Duration heartbeat,
            PipelineExecutionIdentity identity,
            PipelineLogSink logs,
            PipelineFiles files,
            PipelineMetrics metrics,
            PipelineCancellationDispatcher cancellations,
            PipelineValidator validator,
            BuildConfigStore buildConfigs,
            GitRepositoryStore repositories,
            ScriptStore scripts,
            BuildRunStore buildRuns,
            BuildGateway buildGateway,
            StartBuildRunUseCase startBuild,
            RunScriptUseCase startScript,
            CommandRunStore commandRuns,
            StartBuildReleaseUseCase startRelease,
            BuildReleaseStore releases,
            AlertChannelStore channels,
            AlertChannelCipher channelCipher,
            AlertChannelSender channelSender,
            AuditRecorder audit) {
        this.store = store;
        this.unitOfWork = unitOfWork;
        this.clock = clock;
        this.logs = logs;
        this.metrics = metrics;
        this.cancellations = cancellations;
        this.validator = validator;
        PipelineExecutorWiring.Collaborators wiring = PipelineExecutorWiring.create(
                this,
                store,
                approvals,
                unitOfWork,
                clock,
                instanceId,
                lease,
                heartbeat,
                identity,
                logs,
                files,
                metrics,
                cancellations,
                validator,
                buildConfigs,
                repositories,
                scripts,
                buildRuns,
                buildGateway,
                startBuild,
                startScript,
                commandRuns,
                startRelease,
                releases,
                channels,
                channelCipher,
                channelSender,
                audit);
        PipelineExecutorWiring.DispatchCollaborators dispatch = wiring.dispatch();
        this.rows = dispatch.rows();
        this.leases = dispatch.leases();
        this.planner = dispatch.planner();
        this.scriptFanouts = dispatch.scriptFanouts();
        this.notifications = dispatch.notifications();
        this.stageDispatcher = dispatch.stageDispatcher();
        PipelineExecutorWiring.GraphCollaborators graph = wiring.graph();
        this.graphInstances = graph.graphInstances();
        this.subPipelines = graph.subPipelines();
        this.graphScheduler = graph.graphScheduler();
        this.verdict = graph.verdict();
        this.finalizer = graph.finalizer();
        this.cancelPlanner = graph.cancelPlanner();
        this.launcher = graph.launcher();
        this.finisher = graph.finisher();
        this.cancelApplier = graph.cancelApplier();
        PipelineExecutorWiring.LifecycleCollaborators lifecycle = wiring.lifecycle();
        this.admissionCoordinator = lifecycle.admissionCoordinator();
        this.snapshotLoader = lifecycle.snapshotLoader();
        this.cancelConverger = lifecycle.cancelConverger();
        this.tickDriver = lifecycle.tickDriver();
    }

    PipelineSubPipelineCoordinator subPipelines() {
        return subPipelines;
    }

    PipelineGraphScheduler graphScheduler() {
        return graphScheduler;
    }

    PipelineGraphInstanceManager graphInstances() {
        return graphInstances;
    }

    PipelineAdmissionStore admission() {
        return admission;
    }

    int queueMaxDepth() {
        return queueMaxDepth;
    }

    PipelineFeatures features() {
        return features;
    }

    Duration expressionTimeout() {
        return expressionTimeout;
    }

    PipelineChainOutbox chainOutbox() {
        return chainOutbox;
    }

    @Override
    public void run(ApplicationArguments args) {
        drive();
    }

    @Scheduled(fixedDelayString = "${lightningpom.pipeline.poll-interval:1s}")
    public void drive() {
        tickDriver.drive();
    }

    /** Execution results arrive as events; the scheduled sweep remains the lost-event and startup fallback. */
    @EventListener(PipelineProgressEvent.class)
    public void advanceOnExecutionResult(PipelineProgressEvent event) {
        LOG.debug("pipeline execution result {}", event.source());
        tickDriver.sweep();
    }

    void driveRun(PipelineRun run) {
        tickDriver.driveRun(run);
    }

    /** Kept for the collaborator classes; the behaviour lives in {@link PipelinePayloads#boundedMessage}. */
    static String bounded(String message) {
        return PipelinePayloads.boundedMessage(message);
    }

    static final class ReferenceGoneException extends RuntimeException {
        ReferenceGoneException(RuntimeException cause) {
            super(cause.getMessage(), cause);
        }
    }

    static final class UpstreamNotBuiltException extends RuntimeException {
        @Override
        public String getMessage() {
            return "UPSTREAM_NOT_BUILT";
        }
    }
}

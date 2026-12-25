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

import com.lightningpom.core.alert.AlertChannelCipher;
import com.lightningpom.core.alert.AlertChannelSender;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.port.BuildGateway;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.pipeline.client.CommandRunStore;
import com.lightningpom.pipeline.client.RunScriptUseCase;
import com.lightningpom.pipeline.client.ScriptStore;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import com.lightningpom.pipeline.core.pipeline.PipelineApprovalStore;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.pipeline.core.pipeline.PipelineValidator;
import com.lightningpom.pipeline.core.usecase.StartBuildReleaseUseCase;
import com.lightningpom.pipeline.core.usecase.StartBuildRunUseCase;
import java.time.Clock;
import java.time.Duration;

/**
 * Composition root for the executor's collaborators: builds the stage planner, artifact collector, approval
 * gate, dispatchers, graph scheduler, sub-pipeline coordinator and cancel machinery, and gives each one the
 * narrow {@code Host} callbacks it needs.
 *
 * <p>Extracted from {@code PipelineExecutor}'s constructor so the executor file is the tick that drives runs,
 * not the five anonymous adapter blocks that wire the collaborators together. The construction order and the
 * callback targets are unchanged; callbacks are only invoked after construction, so the executor fields they
 * read are assigned by then.
 */
final class PipelineExecutorWiring {

    private PipelineExecutorWiring() {}

    /**
     * Builds the collaborators in the order their constructors require.
     *
     * @param host the executor that owns the resulting fields and receives the callbacks
     */
    static Collaborators create(
            PipelineExecutor host,
            PipelineStore store,
            PipelineApprovalStore approvals,
            UnitOfWork unitOfWork,
            Clock clock,
            String instanceId,
            Duration lease,
            Duration heartbeat,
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
        PipelineStageRows rows = new PipelineStageRows(clock);
        PipelineLeaseManager leases = new PipelineLeaseManager(store, instanceId, lease, heartbeat);
        PipelineStagePlanner planner = new PipelineStagePlanner(store, PipelinePayloads.MAPPER, clock, audit);
        PipelineArtifactCollector artifactCollector =
                new PipelineArtifactCollector(store, store, files, buildConfigs, unitOfWork, clock);
        PipelineApprovalGate approvalGate = new PipelineApprovalGate(store, store, approvals, unitOfWork, clock, logs);
        PipelineScriptFanoutDriver scriptFanouts =
                new PipelineScriptFanoutDriver(store, unitOfWork, clock, PipelineExecutorAdapters.scriptFanouts(host));
        PipelineNotificationDispatcher notifications = new PipelineNotificationDispatcher(
                store,
                channels,
                channelCipher,
                channelSender,
                unitOfWork,
                clock,
                logs,
                cancellations,
                PipelinePayloads.MAPPER,
                PipelineExecutorAdapters.notifications(host));
        PipelineStageDispatcher stageDispatcher = new PipelineStageDispatcher(
                store,
                approvals,
                unitOfWork,
                clock,
                identity,
                logs,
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
                notifications,
                artifactCollector,
                approvalGate,
                PipelineExecutorAdapters.stageDispatcher(host));
        PipelineGraphInstanceManager graphInstances = new PipelineGraphInstanceManager(
                store,
                unitOfWork,
                clock,
                PipelinePayloads.MAPPER,
                metrics,
                cancellations,
                planner,
                PipelineExecutorAdapters.graphInstances(host));
        PipelineSubPipelineCoordinator subPipelines = new PipelineSubPipelineCoordinator(
                store,
                unitOfWork,
                clock,
                PipelinePayloads.MAPPER,
                identity,
                logs,
                metrics,
                artifactCollector,
                PipelineGraphAdapters.subPipelines(host));
        PipelineGraphScheduler graphScheduler = new PipelineGraphScheduler(
                store,
                unitOfWork,
                clock,
                PipelinePayloads.MAPPER,
                metrics,
                cancellations,
                planner,
                graphInstances,
                PipelineGraphAdapters.graphRunLifecycle(host),
                PipelineGraphAdapters.graphStageExecution(host),
                PipelineGraphAdapters.graphPolicy(host));
        PipelineRunVerdictService verdict = new PipelineRunVerdictService(store, store);
        PipelineRunFinalizer finalizer = new PipelineRunFinalizer(
                store, unitOfWork, host::admission, planner, host::chainOutbox, metrics, clock, graphScheduler);
        PipelineCancelPlanner cancelPlanner = new PipelineCancelPlanner(graphScheduler, clock);
        PipelineStageLauncher launcher = new PipelineStageLauncher(
                store,
                unitOfWork,
                clock,
                validator,
                rows,
                stageDispatcher,
                (run, definition, existing) -> host.stageDispatcher.resolve(run, definition, existing),
                host::driveRun);
        PipelineStageFinisher finisher = new PipelineStageFinisher(
                store, unitOfWork, host::admission, planner, metrics, logs, clock, graphScheduler, host::driveRun);
        PipelineCancelApplier cancelApplier =
                new PipelineCancelApplier(store, unitOfWork, clock, graphInstances, cancellations, finisher, finalizer);
        RunAdmissionCoordinator admissionCoordinator =
                new RunAdmissionCoordinator(store, unitOfWork, leases, planner, finalizer, metrics, host::admission);
        RunSnapshotLoader snapshotLoader = new RunSnapshotLoader(finalizer);
        RunCancelConverger cancelConverger = new RunCancelConverger(
                store,
                unitOfWork,
                clock,
                rows,
                finisher,
                finalizer,
                cancelPlanner,
                cancelApplier,
                cancellations,
                scriptFanouts);
        PipelineTickDriver tickDriver = new PipelineTickDriver(
                store,
                clock,
                leases,
                admissionCoordinator,
                snapshotLoader,
                cancelConverger,
                graphScheduler,
                launcher,
                stageDispatcher,
                scriptFanouts,
                verdict,
                finalizer,
                metrics,
                subPipelines,
                notifications,
                planner,
                host::admission);
        return new Collaborators(
                new DispatchCollaborators(rows, leases, planner, scriptFanouts, notifications, stageDispatcher),
                new GraphCollaborators(
                        graphInstances,
                        subPipelines,
                        graphScheduler,
                        verdict,
                        finalizer,
                        cancelPlanner,
                        launcher,
                        finisher,
                        cancelApplier),
                new LifecycleCollaborators(admissionCoordinator, snapshotLoader, cancelConverger, tickDriver));
    }

    /** The collaborators the executor keeps as fields, grouped by the half of the tick that uses them. */
    record Collaborators(DispatchCollaborators dispatch, GraphCollaborators graph, LifecycleCollaborators lifecycle) {}

    record DispatchCollaborators(
            PipelineStageRows rows,
            PipelineLeaseManager leases,
            PipelineStagePlanner planner,
            PipelineScriptFanoutDriver scriptFanouts,
            PipelineNotificationDispatcher notifications,
            PipelineStageDispatcher stageDispatcher) {}

    record GraphCollaborators(
            PipelineGraphInstanceManager graphInstances,
            PipelineSubPipelineCoordinator subPipelines,
            PipelineGraphScheduler graphScheduler,
            PipelineRunVerdictService verdict,
            PipelineRunFinalizer finalizer,
            PipelineCancelPlanner cancelPlanner,
            PipelineStageLauncher launcher,
            PipelineStageFinisher finisher,
            PipelineCancelApplier cancelApplier) {}

    /** The tick-side collaborators assembled last, once the dispatch and graph halves exist. */
    record LifecycleCollaborators(
            RunAdmissionCoordinator admissionCoordinator,
            RunSnapshotLoader snapshotLoader,
            RunCancelConverger cancelConverger,
            PipelineTickDriver tickDriver) {}
}

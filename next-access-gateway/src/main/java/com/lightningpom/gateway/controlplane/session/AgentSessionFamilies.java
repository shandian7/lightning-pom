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
package com.lightningpom.gateway.controlplane.session;

import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.DockerExecListener;
import com.lightningpom.core.port.DockerLogListener;
import com.lightningpom.core.port.DockerRejectedException;
import com.lightningpom.protocol.AgentUpgradeApplyAck;
import com.lightningpom.protocol.AgentUpgradeOfferAck;
import com.lightningpom.protocol.AgentUpgradeReport;
import com.lightningpom.protocol.DockerActionResult;
import com.lightningpom.protocol.DockerExecExit;
import com.lightningpom.protocol.DockerExecOutput;
import com.lightningpom.protocol.DockerImageRemoveResult;
import com.lightningpom.protocol.DockerLogChunk;
import com.lightningpom.protocol.DockerLogClose;
import com.lightningpom.protocol.DockerPullProgress;
import com.lightningpom.protocol.DockerPullResult;
import com.lightningpom.protocol.FileManageResult;
import com.lightningpom.protocol.FileWriteResult;
import com.lightningpom.protocol.ServiceActionResult;
import com.lightningpom.protocol.ServiceDefinitionAck;
import com.lightningpom.protocol.ServiceLogResult;
import com.lightningpom.protocol.SwarmServiceActionResult;
import com.lightningpom.protocol.SwarmServiceUpsertResult;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * The Docker/Swarm and service/file/upgrade answer families of one agent connection: every listing, action, pull,
 * removal, log and exec conversation, and every single-ack waiter.
 *
 * <p>Extracted from {@link AgentSession} as the root of its support hierarchy: the session's per-family methods
 * are inherited, so callers and tests see the same signatures while this class carries the maps they delegate
 * to. Nothing here touches the transport.
 */
abstract class AgentSessionFamilies {

    private final String agentName;

    /**
     * The Docker and Swarm frame families: every listing, action, pull, removal, log and exec conversation
     * this session carries, with the close that ends them all.
     */
    private final DockerFamilyState dockerFamily = new DockerFamilyState();

    /**
     * The service, file and upgrade families: the single-ack conversations. Same shape and same reason as
     * {@link #dockerFamily}.
     */
    private final ServiceFamilyState serviceFamily = new ServiceFamilyState();

    protected AgentSessionFamilies(AgentRecord agent) {
        this.agentName = agent.name();
    }

    /** The agent name the failure messages quote. */
    protected final String agentName() {
        return agentName;
    }

    /** Ends every Docker and Swarm waiter with the given failure; called when the session dies. */
    void abandonAllDockerFamilies(DockerRejectedException gone) {
        dockerFamily.abandonAll(gone);
    }

    /** Ends every service, file and upgrade waiter with the given failure; called when the session dies. */
    void abandonAllServiceFamilies(AgentUnreachableException gone) {
        serviceFamily.abandonAll(gone);
    }

    CompletableFuture<AgentSession.DockerListAnswer> stageDocker(String requestId) {
        return dockerFamily.stageDocker(requestId);
    }

    void abandonDocker(String requestId) {
        dockerFamily.abandonDocker(requestId);
    }

    void deliverDocker(AgentSession.DockerListAnswer answer) {
        dockerFamily.deliverDocker(answer);
    }

    void failDocker(String requestId, String reason) {
        dockerFamily.failOne(requestId, reason);
    }

    CompletableFuture<AgentSession.SwarmListAnswer> stageSwarm(String requestId) {
        return dockerFamily.stageSwarm(requestId);
    }

    void abandonSwarm(String requestId) {
        dockerFamily.abandonSwarm(requestId);
    }

    void deliverSwarm(AgentSession.SwarmListAnswer answer) {
        dockerFamily.deliverSwarm(answer);
    }

    /**
     * Fails one Swarm listing with the reason the agent gave.
     *
     * <p>The failure frame is the one Docker already has, so the reason arrives as text; this is where that
     * text becomes a reason the HTTP layer can answer with.
     */
    void failSwarm(String requestId, String reason) {
        dockerFamily.failSwarm(requestId, reason);
    }

    CompletableFuture<SwarmServiceActionResult> stageSwarmAction(String requestId) {
        return dockerFamily.stageSwarmAction(requestId);
    }

    void abandonSwarmAction(String requestId) {
        dockerFamily.abandonSwarmAction(requestId);
    }

    void deliverSwarmAction(SwarmServiceActionResult result) {
        dockerFamily.deliverSwarmAction(result);
    }

    CompletableFuture<SwarmServiceUpsertResult> stageSwarmUpsert(String requestId) {
        return dockerFamily.stageSwarmUpsert(requestId);
    }

    void abandonSwarmUpsert(String requestId) {
        dockerFamily.abandonSwarmUpsert(requestId);
    }

    void deliverSwarmUpsert(SwarmServiceUpsertResult result) {
        dockerFamily.deliverSwarmUpsert(result);
    }

    CompletableFuture<ServiceDefinitionAck> stageServiceDefinition(String requestId) {
        return serviceFamily.stageServiceDefinition(requestId);
    }

    void abandonServiceDefinition(String requestId) {
        serviceFamily.abandonServiceDefinition(requestId);
    }

    void deliverServiceDefinition(ServiceDefinitionAck ack) {
        serviceFamily.deliverServiceDefinition(ack);
    }

    CompletableFuture<ServiceActionResult> stageServiceAction(String requestId) {
        return serviceFamily.stageServiceAction(requestId);
    }

    void abandonServiceAction(String requestId) {
        serviceFamily.abandonServiceAction(requestId);
    }

    void deliverServiceAction(ServiceActionResult result) {
        serviceFamily.deliverServiceAction(result);
    }

    CompletableFuture<ServiceLogResult> stageServiceLog(String requestId) {
        return serviceFamily.stageServiceLog(requestId);
    }

    void abandonServiceLog(String requestId) {
        serviceFamily.abandonServiceLog(requestId);
    }

    void deliverServiceLog(ServiceLogResult result) {
        serviceFamily.deliverServiceLog(result);
    }

    /** Registers one file browse before its request frame is sent, so the answer cannot race the stage. */
    CompletableFuture<FileManageResult> stageFileManage(String requestId) {
        return serviceFamily.stageFileManage(requestId);
    }

    void completeFileManage(FileManageResult result) {
        serviceFamily.completeFileManage(result);
    }

    CompletableFuture<FileWriteResult> stageFileWrite(String requestId) {
        return serviceFamily.stageFileWrite(requestId);
    }

    void completeFileWrite(FileWriteResult result) {
        serviceFamily.completeFileWrite(result);
    }

    CompletableFuture<AgentUpgradeOfferAck> stageUpgradeOffer(String upgradeId) {
        return serviceFamily.stageUpgradeOffer(upgradeId);
    }

    void completeUpgradeOffer(AgentUpgradeOfferAck ack) {
        serviceFamily.completeUpgradeOffer(ack);
    }

    CompletableFuture<AgentUpgradeApplyAck> stageUpgradeApply(String upgradeId) {
        return serviceFamily.stageUpgradeApply(upgradeId);
    }

    void completeUpgradeApply(AgentUpgradeApplyAck ack) {
        serviceFamily.completeUpgradeApply(ack);
    }

    CompletableFuture<AgentUpgradeReport> stageUpgradeReport(String upgradeId) {
        return serviceFamily.stageUpgradeReport(upgradeId);
    }

    void completeUpgradeReport(AgentUpgradeReport report) {
        serviceFamily.completeUpgradeReport(report);
    }

    void abandonUpgrade(String upgradeId) {
        serviceFamily.abandonUpgrade(agentName, upgradeId);
    }

    void abandonFileWrite(String requestId) {
        serviceFamily.abandonFileWrite(agentName, requestId);
    }

    void abandonFileManage(String requestId) {
        serviceFamily.abandonFileManage(agentName, requestId);
    }

    /** Registers one log stream before its open frame is sent, so the first chunk cannot race the stage. */
    public void stageDockerLog(String requestId, DockerLogListener listener) {
        dockerFamily.stageDockerLog(requestId, listener);
    }

    /** Drops one stream the gateway stopped caring about, without answering the listener that closed it. */
    void abandonDockerLog(String requestId) {
        dockerFamily.abandonDockerLog(requestId);
    }

    /** Chunks are dropped when nobody drives that stream: a late frame is not an error, and keeping it would grow a map. */
    void deliverDockerLogChunk(DockerLogChunk chunk) {
        dockerFamily.deliverDockerLogChunk(chunk);
    }

    void deliverDockerLogClose(DockerLogClose close) {
        dockerFamily.deliverDockerLogClose(close);
    }

    /** Ends one stream; the answer says whether this caller was the one that ended it. */
    boolean failDockerLog(String requestId, String reason) {
        return dockerFamily.failDockerLog(requestId, reason);
    }

    /** Registers one exec session before its open frame is sent, so the first output cannot race the stage. */
    public void stageDockerExec(String requestId, DockerExecListener listener) {
        dockerFamily.stageDockerExec(requestId, listener);
    }

    /** Drops one session the gateway stopped caring about, without answering the listener that closed it. */
    void abandonDockerExec(String requestId) {
        dockerFamily.abandonDockerExec(requestId);
    }

    /**
     * Output is dropped when nobody drives that session: a late frame for a terminal the caller closed is not
     * an error, and keeping it would grow a map.
     */
    void deliverDockerExecOutput(DockerExecOutput output) {
        dockerFamily.deliverDockerExecOutput(output);
    }

    /** The process ended; the waiter is removed before the listener hears the one terminal it gets. */
    void deliverDockerExecExit(DockerExecExit exit) {
        dockerFamily.deliverDockerExecExit(exit);
    }

    /** Ends one session; the answer says whether this caller was the one that ended it. */
    boolean failDockerExec(String requestId, String reason) {
        return dockerFamily.failDockerExec(requestId, reason);
    }

    CompletableFuture<DockerPullResult> stageDockerPull(String requestId, Consumer<DockerPullProgress> progress) {
        return dockerFamily.stageDockerPull(requestId, progress);
    }

    void abandonDockerPull(String requestId) {
        dockerFamily.abandonDockerPull(requestId);
    }

    void deliverDockerPull(DockerPullResult result) {
        dockerFamily.deliverDockerPull(result);
    }

    void deliverDockerPullProgress(DockerPullProgress progress) {
        dockerFamily.deliverDockerPullProgress(progress);
    }

    CompletableFuture<DockerImageRemoveResult> stageDockerImageRemove(String requestId) {
        return dockerFamily.stageDockerImageRemove(requestId);
    }

    void abandonDockerImageRemove(String requestId) {
        dockerFamily.abandonDockerImageRemove(requestId);
    }

    void deliverDockerImageRemove(DockerImageRemoveResult result) {
        dockerFamily.deliverDockerImageRemove(result);
    }

    CompletableFuture<DockerActionResult> stageDockerAction(String requestId) {
        return dockerFamily.stageDockerAction(requestId);
    }

    void abandonDockerAction(String requestId) {
        dockerFamily.abandonDockerAction(requestId);
    }

    void deliverDockerAction(DockerActionResult result) {
        dockerFamily.deliverDockerAction(result);
    }
}

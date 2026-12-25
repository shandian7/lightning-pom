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

import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.protocol.AgentUpgradeApplyAck;
import com.lightningpom.protocol.AgentUpgradeOfferAck;
import com.lightningpom.protocol.AgentUpgradeReport;
import com.lightningpom.protocol.FileManageResult;
import com.lightningpom.protocol.FileWriteResult;
import com.lightningpom.protocol.ServiceActionResult;
import com.lightningpom.protocol.ServiceDefinitionAck;
import com.lightningpom.protocol.ServiceLogResult;
import java.util.concurrent.CompletableFuture;

/**
 * The service supervision, file browse and agent-upgrade frame families of one agent session: the answer
 * maps for everything that is a single ack rather than a stream, and the one place that ends them all when
 * the session dies.
 *
 * <p>Extracted from {@link AgentSession} alongside {@link DockerFamilyState}; the session's public
 * per-family methods stay where they were and delegate here.
 */
final class ServiceFamilyState {

    /** Service definition upserts/deletes this session is waiting for; the answer is the agent's ack. */
    private final PendingAnswers<ServiceDefinitionAck> serviceDefinitions = new PendingAnswers<>();

    /** Service start/stop/restart this session is waiting for; the answer is the agent's action result. */
    private final PendingAnswers<ServiceActionResult> serviceActions = new PendingAnswers<>();

    /** Service log tails and clears this session is waiting for; the answer is the agent's result. */
    private final PendingAnswers<ServiceLogResult> serviceLogs = new PendingAnswers<>();

    /** Read-only file browses this session is waiting for; the answer is a listing or a text preview. */
    private final PendingAnswers<FileManageResult> fileManages = new PendingAnswers<>();

    /** File writes this session is waiting for; one explicit action, one answer. */
    private final PendingAnswers<FileWriteResult> fileWrites = new PendingAnswers<>();

    private final PendingAnswers<AgentUpgradeOfferAck> upgradeOffers = new PendingAnswers<>();
    private final PendingAnswers<AgentUpgradeApplyAck> upgradeApplies = new PendingAnswers<>();
    private final PendingAnswers<AgentUpgradeReport> upgradeReports = new PendingAnswers<>();

    CompletableFuture<ServiceDefinitionAck> stageServiceDefinition(String requestId) {
        return serviceDefinitions.stage(requestId);
    }

    void abandonServiceDefinition(String requestId) {
        serviceDefinitions.abandon(requestId);
    }

    void deliverServiceDefinition(ServiceDefinitionAck ack) {
        serviceDefinitions.deliver(ack.requestId(), ack);
    }

    CompletableFuture<ServiceActionResult> stageServiceAction(String requestId) {
        return serviceActions.stage(requestId);
    }

    void abandonServiceAction(String requestId) {
        serviceActions.abandon(requestId);
    }

    void deliverServiceAction(ServiceActionResult result) {
        serviceActions.deliver(result.requestId(), result);
    }

    CompletableFuture<ServiceLogResult> stageServiceLog(String requestId) {
        return serviceLogs.stage(requestId);
    }

    void abandonServiceLog(String requestId) {
        serviceLogs.abandon(requestId);
    }

    void deliverServiceLog(ServiceLogResult result) {
        serviceLogs.deliver(result.requestId(), result);
    }

    /** Registers one file browse before its request frame is sent, so the answer cannot race the stage. */
    CompletableFuture<FileManageResult> stageFileManage(String requestId) {
        return fileManages.stage(requestId);
    }

    void completeFileManage(FileManageResult result) {
        fileManages.deliver(result.requestId(), result);
    }

    CompletableFuture<FileWriteResult> stageFileWrite(String requestId) {
        return fileWrites.stage(requestId);
    }

    void completeFileWrite(FileWriteResult result) {
        fileWrites.deliver(result.requestId(), result);
    }

    void abandonFileWrite(String agentName, String requestId) {
        fileWrites.fail(
                requestId, new AgentUnreachableException("agent " + agentName + " did not answer the file write"));
    }

    void abandonFileManage(String agentName, String requestId) {
        fileManages.fail(
                requestId, new AgentUnreachableException("agent " + agentName + " did not answer the file browse"));
    }

    CompletableFuture<AgentUpgradeOfferAck> stageUpgradeOffer(String upgradeId) {
        return upgradeOffers.stage(upgradeId);
    }

    void completeUpgradeOffer(AgentUpgradeOfferAck ack) {
        upgradeOffers.deliver(ack.upgradeId(), ack);
    }

    CompletableFuture<AgentUpgradeApplyAck> stageUpgradeApply(String upgradeId) {
        return upgradeApplies.stage(upgradeId);
    }

    void completeUpgradeApply(AgentUpgradeApplyAck ack) {
        upgradeApplies.deliver(ack.upgradeId(), ack);
    }

    CompletableFuture<AgentUpgradeReport> stageUpgradeReport(String upgradeId) {
        return upgradeReports.stage(upgradeId);
    }

    void completeUpgradeReport(AgentUpgradeReport report) {
        upgradeReports.deliver(report.upgradeId(), report);
    }

    void abandonUpgrade(String agentName, String upgradeId) {
        AgentUnreachableException left = new AgentUnreachableException("agent " + agentName + " left the upgrade");
        upgradeOffers.fail(upgradeId, left);
        upgradeApplies.fail(upgradeId, left);
        upgradeReports.fail(upgradeId, left);
    }

    /**
     * Ends every service, file and upgrade waiter on a session that has closed. A definition ack and an
     * action result travel on the same socket as the Docker families; parking on them after the close would
     * report a slow machine instead of a machine that is no longer there. The definition row stands either
     * way - the reconcile on the next connect re-delivers it - so the failure is the caller's answer, not a
     * lost write.
     */
    void abandonAll(AgentUnreachableException gone) {
        serviceDefinitions.failAll(gone);
        serviceActions.failAll(gone);
        serviceLogs.failAll(gone);
        fileManages.failAll(gone);
        fileWrites.failAll(gone);
        upgradeOffers.failAll(gone);
        upgradeApplies.failAll(gone);
        upgradeReports.failAll(gone);
    }
}

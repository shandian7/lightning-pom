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
 * The service/file/upgrade answer families of one agent connection: the single-ack waiters.
 *
 * <p>Extracted from {@link AgentSession} as the root of its support hierarchy: the session's per-family methods
 * are inherited, so callers and tests see the same signatures while this class carries the map they delegate
 * to. Nothing here touches the transport. The Docker and Swarm families live in
 * {@link AgentSessionDockerFamilies}.
 */
abstract class AgentSessionFamilies {

    private final String agentName;

    /**
     * The service, file and upgrade families: the single-ack conversations.
     */
    private final ServiceFamilyState serviceFamily = new ServiceFamilyState();

    protected AgentSessionFamilies(AgentRecord agent) {
        this.agentName = agent.name();
    }

    /** The agent name the failure messages quote. */
    protected final String agentName() {
        return agentName;
    }

    /** Ends every service, file and upgrade waiter with the given failure; called when the session dies. */
    void abandonAllServiceFamilies(AgentUnreachableException gone) {
        serviceFamily.abandonAll(gone);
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
}

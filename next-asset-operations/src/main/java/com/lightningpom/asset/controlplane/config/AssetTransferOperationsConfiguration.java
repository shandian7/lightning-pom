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
package com.lightningpom.asset.controlplane.config;

import com.lightningpom.asset.controlplane.transfer.TransferSpool;
import com.lightningpom.asset.core.transfer.PullSpoolReconciler;
import com.lightningpom.asset.core.usecase.CancelTransferUseCase;
import com.lightningpom.asset.core.usecase.ListTransfersUseCase;
import com.lightningpom.asset.core.usecase.PullFileUseCase;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.FilePullGateway;
import com.lightningpom.core.port.FileTransferControl;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.port.UnitOfWork;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class AssetTransferOperationsConfiguration {

    @Bean
    PullFileUseCase pullFileUseCase(
            AgentStore agents,
            FilePullGateway transfers,
            AuditRecorder audit,
            TransferLedger ledger,
            UnitOfWork unitOfWork,
            TransferSpool spool,
            PullSpoolReconciler reconciler,
            AuditGapCounter auditGaps,
            @Value("${lightningpom.transfer.expiry-hours:4}") long expiryHours) {
        return new PullFileUseCase(
                agents,
                transfers,
                audit,
                ledger,
                unitOfWork,
                spool,
                reconciler,
                Duration.ofHours(expiryHours),
                auditGaps);
    }

    /**
     * The pull half of the orphan question: the spool knows a published file and an expired partial,
     * the ledger knows whose chain the row belongs to, and a pull entry is the only moment this project is
     * willing to look.
     */
    @Bean
    PullSpoolReconciler pullSpoolReconciler(TransferLedger ledger, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new PullSpoolReconciler(ledger, audit, unitOfWork);
    }

    @Bean
    ListTransfersUseCase listTransfersUseCase(TransferLedger ledger) {
        return new ListTransfersUseCase(ledger);
    }

    @Bean
    CancelTransferUseCase cancelTransferUseCase(
            AgentStore agents,
            TransferLedger ledger,
            FileTransferControl control,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        return new CancelTransferUseCase(agents, ledger, control, audit, unitOfWork);
    }
}

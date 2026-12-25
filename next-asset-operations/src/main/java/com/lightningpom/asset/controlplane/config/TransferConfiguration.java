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

import com.lightningpom.controlplane.session.ProgressWatch;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.FilePushGateway;
import com.lightningpom.core.port.FileWriteGateway;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.usecase.PushFileUseCase;
import com.lightningpom.core.usecase.WriteAgentFileUseCase;
import java.nio.file.Path;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class TransferConfiguration {

    @Bean
    ProgressWatch progressWatch(TransferLedger ledger) {
        // Same reasoning as the watch above, and the same reason for it to exist once: both directions drive
        // transfers, both owe the row the same "these bytes arrived" statement, and the floor they write on
        // must not be a second implementation of the answer to "is this stuck".
        return new ProgressWatch(ledger);
    }

    private static Path spoolDirectory(String configured) {
        return configured.isBlank()
                ? Path.of(System.getProperty("java.io.tmpdir"), "lightningpom-file-spool")
                : Path.of(configured);
    }

    @Bean
    PushFileUseCase pushFileUseCase(
            AgentStore agents,
            FilePushGateway transfers,
            AuditRecorder audit,
            TransferLedger ledger,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps,
            @Value("${lightningpom.transfer.expiry-hours:4}") long expiryHours) {
        // The table's keep window is the transfer's own expiry, on purpose: one knob decides how long a
        // partial survives on a customer machine and how long its row stays in the operational table, and a
        // deployment that changes one cannot forget the other.
        return new PushFileUseCase(
                agents, transfers, audit, ledger, unitOfWork, Duration.ofHours(expiryHours), auditGaps);
    }

    @Bean
    WriteAgentFileUseCase writeAgentFileUseCase(
            AgentStore agents,
            FileWriteGateway writes,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter gaps) {
        return new WriteAgentFileUseCase(agents, writes, audit, unitOfWork, gaps);
    }
}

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

import com.lightningpom.asset.controlplane.terminal.TerminalRegistry;
import com.lightningpom.asset.controlplane.terminal.TerminalWebSocketHandler;
import com.lightningpom.asset.core.terminal.TerminalTicketStore;
import com.lightningpom.asset.core.usecase.IssueTerminalTicketUseCase;
import com.lightningpom.core.asset.AssetSecretCipher;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.port.UnitOfWork;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class TerminalConfiguration {

    @Bean
    TerminalRegistry terminalRegistry(
            @Value("${lightningpom.terminal.max-per-user:2}") int maxPerUser,
            @Value("${lightningpom.terminal.max-per-tenant:8}") int maxPerTenant) {
        return new TerminalRegistry(maxPerUser, maxPerTenant);
    }

    @Bean
    IssueTerminalTicketUseCase issueTerminalTicketUseCase(
            AssetStore assets, TerminalTicketStore tickets, TerminalRegistry registry) {
        return new IssueTerminalTicketUseCase(assets, tickets, registry);
    }

    @Bean
    TerminalWebSocketHandler terminalWebSocketHandler(
            AssetStore assets,
            AssetSecretCipher cipher,
            TerminalTicketStore tickets,
            TerminalRegistry registry,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            SessionRegistry sessions,
            TenantStore tenants,
            @Value("${lightningpom.terminal.idle-timeout-seconds:600}") long idleTimeoutSeconds,
            @Value("${lightningpom.terminal.max-duration-seconds:14400}") long maxDurationSeconds) {
        return new TerminalWebSocketHandler(
                assets,
                cipher,
                tickets,
                registry,
                audit,
                unitOfWork,
                sessions,
                tenants,
                Duration.ofSeconds(idleTimeoutSeconds),
                Duration.ofSeconds(maxDurationSeconds));
    }
}

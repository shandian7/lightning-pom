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
package com.lightningpom.observability.config;

import com.lightningpom.core.alert.AlertChannelCipher;
import com.lightningpom.core.alert.AlertChannelSender;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.service.ServiceRuntimeStore;
import com.lightningpom.observability.client.AgentSessionHandler;
import com.lightningpom.observability.controlplane.application.MonitorCheckScheduler;
import com.lightningpom.observability.controlplane.monitor.MonitorProbePolicy;
import com.lightningpom.observability.controlplane.monitor.MonitorProber;
import com.lightningpom.observability.core.monitor.MonitorProbe;
import com.lightningpom.observability.core.monitor.MonitorStore;
import com.lightningpom.observability.core.usecase.ManageMonitorItemsUseCase;
import com.lightningpom.observability.core.usecase.RunMonitorChecksUseCase;
import com.lightningpom.observability.infra.jdbc.monitor.JdbcMonitorStore;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

/** The monitor domain's beans, kept apart from the alert configuration so neither class grows too many methods. */
@Configuration(proxyBeanMethods = false)
public class MonitorConfiguration {

    @Bean
    MonitorStore monitorStore(JdbcTemplate jdbc) {
        return new JdbcMonitorStore(jdbc);
    }

    @Bean
    MonitorProbePolicy monitorProbePolicy(
            @Value("${lightningpom.monitor.probe.allow-private:true}") boolean allowPrivate) {
        return new MonitorProbePolicy(allowPrivate);
    }

    @Bean
    MonitorProbe monitorProbe(MonitorProbePolicy policy, AgentSessionHandler sessions, ServiceRuntimeStore services) {
        return new MonitorProber(policy, sessions::agentResources, services);
    }

    @Bean
    ManageMonitorItemsUseCase manageMonitorItemsUseCase(
            MonitorStore store, AlertChannelStore channels, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new ManageMonitorItemsUseCase(store, channels, audit, unitOfWork);
    }

    @Bean
    RunMonitorChecksUseCase runMonitorChecksUseCase(
            MonitorStore store,
            MonitorProbe probe,
            AlertChannelStore channels,
            AlertChannelCipher cipher,
            AlertChannelSender sender) {
        return new RunMonitorChecksUseCase(store, probe, channels, cipher, sender);
    }

    @Bean
    MonitorCheckScheduler monitorCheckScheduler(
            RunMonitorChecksUseCase runner,
            MonitorStore store,
            Clock clock,
            @Value("${lightningpom.monitor.history-retention-days:30}") int retentionDays) {
        return new MonitorCheckScheduler(runner, store, clock, retentionDays);
    }
}

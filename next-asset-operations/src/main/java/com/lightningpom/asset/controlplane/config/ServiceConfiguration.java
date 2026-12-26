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

import com.lightningpom.asset.client.AgentSessionBroker;
import com.lightningpom.asset.controlplane.application.ServiceSessionMirror;
import com.lightningpom.asset.core.script.ScriptStore;
import com.lightningpom.asset.core.service.ServiceDefinitionStore;
import com.lightningpom.asset.core.service.ServiceEnvironmentCipher;
import com.lightningpom.asset.core.usecase.ClearServiceLogsUseCase;
import com.lightningpom.asset.core.usecase.CreateServiceUseCase;
import com.lightningpom.asset.core.usecase.DeleteServiceUseCase;
import com.lightningpom.asset.core.usecase.GetServiceRuntimeUseCase;
import com.lightningpom.asset.core.usecase.GetServiceUseCase;
import com.lightningpom.asset.core.usecase.ListServicesUseCase;
import com.lightningpom.asset.core.usecase.ReadServiceLogsUseCase;
import com.lightningpom.asset.core.usecase.ReadServiceRuntimeUseCase;
import com.lightningpom.asset.core.usecase.ReconcileServicesUseCase;
import com.lightningpom.asset.core.usecase.RecordServiceRuntimeUseCase;
import com.lightningpom.asset.core.usecase.RestartServiceUseCase;
import com.lightningpom.asset.core.usecase.StartServiceUseCase;
import com.lightningpom.asset.core.usecase.StopServiceUseCase;
import com.lightningpom.asset.core.usecase.UpdateServiceUseCase;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.ServiceGateway;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.service.ServiceRuntimeStore;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class ServiceConfiguration {

    @Bean
    CreateServiceUseCase createServiceUseCase(
            ServiceDefinitionStore definitions,
            ServiceEnvironmentCipher cipher,
            AgentStore agents,
            ServiceGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            ScriptStore scripts) {
        return new CreateServiceUseCase(definitions, cipher, agents, gateway, audit, unitOfWork, scripts);
    }

    @Bean
    ListServicesUseCase listServicesUseCase(ServiceDefinitionStore definitions) {
        return new ListServicesUseCase(definitions);
    }

    @Bean
    GetServiceUseCase getServiceUseCase(ServiceDefinitionStore definitions) {
        return new GetServiceUseCase(definitions);
    }

    @Bean
    GetServiceRuntimeUseCase getServiceRuntimeUseCase(ServiceRuntimeStore runtimes) {
        return new GetServiceRuntimeUseCase(runtimes);
    }

    /**
     * The runtime mirror as the caller may read it: the tenant comes from the caller, never from the row the
     * mirror happens to sit next to.
     */
    @Bean
    ReadServiceRuntimeUseCase readServiceRuntimeUseCase(ServiceRuntimeStore runtimes) {
        return new ReadServiceRuntimeUseCase(runtimes);
    }

    @Bean
    UpdateServiceUseCase updateServiceUseCase(
            ServiceDefinitionStore definitions,
            ServiceEnvironmentCipher cipher,
            AgentStore agents,
            ServiceGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            ScriptStore scripts) {
        return new UpdateServiceUseCase(definitions, cipher, agents, gateway, audit, unitOfWork, scripts);
    }

    @Bean
    DeleteServiceUseCase deleteServiceUseCase(
            ServiceDefinitionStore definitions,
            ServiceRuntimeStore runtimes,
            AgentStore agents,
            ServiceGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        return new DeleteServiceUseCase(definitions, runtimes, agents, gateway, audit, unitOfWork);
    }

    @Bean
    StartServiceUseCase startServiceUseCase(
            ServiceDefinitionStore definitions,
            AgentStore agents,
            ServiceGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new StartServiceUseCase(definitions, agents, gateway, audit, unitOfWork, auditGaps);
    }

    @Bean
    StopServiceUseCase stopServiceUseCase(
            ServiceDefinitionStore definitions,
            AgentStore agents,
            ServiceGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new StopServiceUseCase(definitions, agents, gateway, audit, unitOfWork, auditGaps);
    }

    @Bean
    RestartServiceUseCase restartServiceUseCase(
            ServiceDefinitionStore definitions,
            AgentStore agents,
            ServiceGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new RestartServiceUseCase(definitions, agents, gateway, audit, unitOfWork, auditGaps);
    }

    @Bean
    ReadServiceLogsUseCase readServiceLogsUseCase(
            ServiceDefinitionStore definitions, AgentStore agents, ServiceGateway gateway) {
        return new ReadServiceLogsUseCase(definitions, agents, gateway);
    }

    @Bean
    ClearServiceLogsUseCase clearServiceLogsUseCase(
            ServiceDefinitionStore definitions,
            AgentStore agents,
            ServiceGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new ClearServiceLogsUseCase(definitions, agents, gateway, audit, unitOfWork, auditGaps);
    }

    @Bean
    ReconcileServicesUseCase reconcileServicesUseCase(
            ServiceDefinitionStore definitions,
            ServiceEnvironmentCipher cipher,
            AgentStore agents,
            ServiceGateway gateway) {
        return new ReconcileServicesUseCase(definitions, cipher, agents, gateway);
    }

    @Bean
    RecordServiceRuntimeUseCase recordServiceRuntimeUseCase(
            ServiceDefinitionStore definitions, ServiceRuntimeStore runtimes) {
        return new RecordServiceRuntimeUseCase(definitions, runtimes);
    }

    @Bean(destroyMethod = "close")
    ServiceSessionMirror serviceSessionMirror(
            ReconcileServicesUseCase reconcile, RecordServiceRuntimeUseCase runtime, AgentSessionBroker sessions) {
        ServiceSessionMirror mirror = new ServiceSessionMirror(reconcile, runtime);
        sessions.serviceListener(mirror);
        return mirror;
    }
}

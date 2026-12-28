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

import com.lightningpom.asset.controlplane.docker.DockerExecRegistry;
import com.lightningpom.asset.controlplane.docker.DockerPullExecutor;
import com.lightningpom.asset.controlplane.docker.DockerPullRegistry;
import com.lightningpom.asset.controlplane.docker.DockerPullService;
import com.lightningpom.asset.core.usecase.CreateDockerRegistryUseCase;
import com.lightningpom.asset.core.usecase.PullImageUseCase;
import com.lightningpom.asset.core.usecase.RemoveImageUseCase;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.docker.DockerRegistryCipher;
import com.lightningpom.core.docker.DockerRegistryStore;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.DockerGateway;
import com.lightningpom.core.port.DockerSwarmGateway;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.usecase.ChangeContainerStateUseCase;
import com.lightningpom.core.usecase.ChangeSwarmClusterUseCase;
import com.lightningpom.core.usecase.ChangeSwarmServiceUseCase;
import com.lightningpom.core.usecase.DeleteDockerRegistryUseCase;
import com.lightningpom.core.usecase.ListDockerContainersUseCase;
import com.lightningpom.core.usecase.ListDockerImagesUseCase;
import com.lightningpom.core.usecase.ListDockerNetworksUseCase;
import com.lightningpom.core.usecase.ListDockerRegistriesUseCase;
import com.lightningpom.core.usecase.ListDockerVolumesUseCase;
import com.lightningpom.core.usecase.ListSwarmNodesUseCase;
import com.lightningpom.core.usecase.ListSwarmServicesUseCase;
import com.lightningpom.core.usecase.ListSwarmTasksUseCase;
import com.lightningpom.core.usecase.OpenDockerExecUseCase;
import com.lightningpom.core.usecase.OpenDockerLogsUseCase;
import com.lightningpom.core.usecase.OpenSwarmLogsUseCase;
import com.lightningpom.core.usecase.UpsertSwarmServiceUseCase;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class DockerConfiguration {

    @Bean
    ListDockerRegistriesUseCase listDockerRegistriesUseCase(DockerRegistryStore registries) {
        return new ListDockerRegistriesUseCase(registries);
    }

    @Bean
    DeleteDockerRegistryUseCase deleteDockerRegistryUseCase(
            DockerRegistryStore registries, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new DeleteDockerRegistryUseCase(registries, audit, unitOfWork);
    }

    @Bean
    ListDockerContainersUseCase listDockerContainersUseCase(AgentStore agents, DockerGateway docker) {
        return new ListDockerContainersUseCase(agents, docker);
    }

    @Bean
    ListDockerImagesUseCase listDockerImagesUseCase(AgentStore agents, DockerGateway docker) {
        return new ListDockerImagesUseCase(agents, docker);
    }

    @Bean
    ListDockerNetworksUseCase listDockerNetworksUseCase(AgentStore agents, DockerGateway docker) {
        return new ListDockerNetworksUseCase(agents, docker);
    }

    @Bean
    ListDockerVolumesUseCase listDockerVolumesUseCase(AgentStore agents, DockerGateway docker) {
        return new ListDockerVolumesUseCase(agents, docker);
    }

    @Bean
    OpenDockerLogsUseCase openDockerLogsUseCase(AgentStore agents, DockerGateway docker) {
        return new OpenDockerLogsUseCase(agents, docker);
    }

    @Bean
    ChangeContainerStateUseCase changeContainerStateUseCase(
            AgentStore agents,
            DockerGateway docker,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new ChangeContainerStateUseCase(agents, docker, audit, unitOfWork, auditGaps);
    }

    @Bean
    OpenDockerExecUseCase openDockerExecUseCase(
            AgentStore agents, DockerGateway docker, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new OpenDockerExecUseCase(agents, docker, audit, unitOfWork);
    }

    @Bean
    ListSwarmNodesUseCase listSwarmNodesUseCase(AgentStore agents, DockerSwarmGateway swarm) {
        return new ListSwarmNodesUseCase(agents, swarm);
    }

    @Bean
    ListSwarmServicesUseCase listSwarmServicesUseCase(AgentStore agents, DockerSwarmGateway swarm) {
        return new ListSwarmServicesUseCase(agents, swarm);
    }

    @Bean
    ListSwarmTasksUseCase listSwarmTasksUseCase(AgentStore agents, DockerSwarmGateway swarm) {
        return new ListSwarmTasksUseCase(agents, swarm);
    }

    @Bean
    ChangeSwarmServiceUseCase changeSwarmServiceUseCase(
            AgentStore agents,
            DockerSwarmGateway swarm,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new ChangeSwarmServiceUseCase(agents, swarm, audit, unitOfWork, auditGaps);
    }

    @Bean
    ChangeSwarmClusterUseCase changeSwarmClusterUseCase(
            AgentStore agents,
            DockerSwarmGateway swarm,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new ChangeSwarmClusterUseCase(agents, swarm, audit, unitOfWork, auditGaps);
    }

    @Bean
    UpsertSwarmServiceUseCase upsertSwarmServiceUseCase(
            AgentStore agents,
            DockerSwarmGateway swarm,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new UpsertSwarmServiceUseCase(agents, swarm, audit, unitOfWork, auditGaps);
    }

    @Bean
    OpenSwarmLogsUseCase openSwarmLogsUseCase(AgentStore agents, DockerSwarmGateway swarm) {
        return new OpenSwarmLogsUseCase(agents, swarm);
    }

    @Bean
    CreateDockerRegistryUseCase createDockerRegistryUseCase(
            DockerRegistryStore registries, DockerRegistryCipher cipher, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new CreateDockerRegistryUseCase(registries, cipher, audit, unitOfWork);
    }

    @Bean
    PullImageUseCase pullImageUseCase(
            AgentStore agents,
            DockerRegistryStore registries,
            DockerRegistryCipher cipher,
            DockerGateway docker,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new PullImageUseCase(agents, registries, cipher, docker, audit, unitOfWork, auditGaps);
    }

    @Bean
    RemoveImageUseCase removeImageUseCase(
            AgentStore agents,
            DockerGateway docker,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new RemoveImageUseCase(agents, docker, audit, unitOfWork, auditGaps);
    }

    @Bean
    DockerPullRegistry dockerPullRegistry() {
        return new DockerPullRegistry();
    }

    @Bean
    DockerExecRegistry dockerExecRegistry() {
        return new DockerExecRegistry();
    }

    @Bean(destroyMethod = "close")
    DockerPullExecutor dockerPullExecutor() {
        return new DockerPullExecutor();
    }

    @Bean
    DockerPullService dockerPullService(
            PullImageUseCase pulls, DockerPullRegistry registry, DockerPullExecutor executor) {
        return new DockerPullService(pulls, registry, executor);
    }
}

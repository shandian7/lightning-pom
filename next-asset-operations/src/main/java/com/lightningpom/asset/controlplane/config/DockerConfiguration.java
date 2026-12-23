package com.lightningpom.asset.controlplane.config;

import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditRecorder;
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
}

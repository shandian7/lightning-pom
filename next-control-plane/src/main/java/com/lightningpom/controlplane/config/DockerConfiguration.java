package com.lightningpom.controlplane.config;

import com.lightningpom.controlplane.docker.AesGcmDockerRegistryCipher;
import com.lightningpom.controlplane.docker.DockerExecRegistry;
import com.lightningpom.controlplane.docker.DockerPullExecutor;
import com.lightningpom.controlplane.docker.DockerPullRegistry;
import com.lightningpom.controlplane.docker.DockerPullService;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.docker.DockerRegistryCipher;
import com.lightningpom.core.docker.DockerRegistryStore;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.DockerGateway;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.usecase.CreateDockerRegistryUseCase;
import com.lightningpom.core.usecase.DeleteDockerRegistryUseCase;
import com.lightningpom.core.usecase.ListDockerRegistriesUseCase;
import com.lightningpom.core.usecase.PullImageUseCase;
import com.lightningpom.core.usecase.RemoveImageUseCase;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Docker's credential, image and exec wiring. The read and container-action use cases live with the session
 * configuration because their only collaborator is the gateway; these need the registry store, the cipher, the
 * pull worker and the in-memory exec registry, which is why they are here.
 */
@Configuration(proxyBeanMethods = false)
public class DockerConfiguration {

    @Bean
    DockerRegistryCipher dockerRegistryCipher(CredentialKeyring keyring) {
        return new AesGcmDockerRegistryCipher(keyring);
    }

    @Bean
    CreateDockerRegistryUseCase createDockerRegistryUseCase(
            DockerRegistryStore registries, DockerRegistryCipher cipher, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new CreateDockerRegistryUseCase(registries, cipher, audit, unitOfWork);
    }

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

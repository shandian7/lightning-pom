package com.lightningpom.pipeline.controlplane.config;

import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.build.GitRepositoryCipher;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.usecase.CreateGitRepositoryUseCase;
import com.lightningpom.core.usecase.ListGitRepositoriesUseCase;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class BuildConfiguration {

    @Bean
    CreateGitRepositoryUseCase createGitRepositoryUseCase(
            GitRepositoryStore repositories, GitRepositoryCipher cipher, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new CreateGitRepositoryUseCase(repositories, cipher, audit, unitOfWork);
    }

    @Bean
    ListGitRepositoriesUseCase listGitRepositoriesUseCase(GitRepositoryStore repositories) {
        return new ListGitRepositoriesUseCase(repositories);
    }
}

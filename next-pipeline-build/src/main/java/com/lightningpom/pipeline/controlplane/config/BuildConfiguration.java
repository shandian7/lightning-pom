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

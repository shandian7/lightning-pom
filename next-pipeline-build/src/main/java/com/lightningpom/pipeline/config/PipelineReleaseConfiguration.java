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
package com.lightningpom.pipeline.config;

import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.build.BuildReleaseRollbackStore;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.build.BuildScheduleStore;
import com.lightningpom.core.build.GitRepositoryCipher;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.BuildGateway;
import com.lightningpom.core.port.ReleaseBackupStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.pipeline.client.ScriptStore;
import com.lightningpom.pipeline.controlplane.application.BuildCronScheduler;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.build.BuildReleaseDriver;
import com.lightningpom.pipeline.core.build.BuildReleaseFileStore;
import com.lightningpom.pipeline.core.build.BuildReleaseStepStore;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import com.lightningpom.pipeline.core.usecase.CancelBuildReleaseUseCase;
import com.lightningpom.pipeline.core.usecase.DeleteBuildConfigUseCase;
import com.lightningpom.pipeline.core.usecase.FinishBuildReleaseUseCase;
import com.lightningpom.pipeline.core.usecase.ListBuildReleasesUseCase;
import com.lightningpom.pipeline.core.usecase.RollbackBuildReleaseUseCase;
import com.lightningpom.pipeline.core.usecase.StartBuildReleaseUseCase;
import com.lightningpom.pipeline.core.usecase.StartBuildRunUseCase;
import com.lightningpom.pipeline.core.usecase.ViewBuildReleaseStepsUseCase;
import com.lightningpom.pipeline.core.usecase.ViewBuildReleaseUseCase;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class PipelineReleaseConfiguration {

    @Bean
    StartBuildReleaseUseCase startBuildReleaseUseCase(
            BuildConfigStore configs,
            BuildRunStore runs,
            BuildReleaseStore releases,
            AgentStore agents,
            ScriptStore scripts,
            BuildReleaseDriver driver,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new StartBuildReleaseUseCase(
                configs, runs, releases, agents, scripts, driver, audit, unitOfWork, auditGaps);
    }

    @Bean
    FinishBuildReleaseUseCase finishBuildReleaseUseCase(
            BuildReleaseStore releases, AuditRecorder audit, UnitOfWork unitOfWork, AuditGapCounter auditGaps) {
        return new FinishBuildReleaseUseCase(releases, audit, unitOfWork, auditGaps);
    }

    @Bean
    RollbackBuildReleaseUseCase rollbackBuildReleaseUseCase(
            BuildReleaseStore releases,
            BuildReleaseFileStore files,
            BuildReleaseRollbackStore rollbacks,
            ReleaseBackupStore backups,
            BuildConfigStore configs,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        return new RollbackBuildReleaseUseCase(releases, files, rollbacks, backups, configs, audit, unitOfWork);
    }

    @Bean
    CancelBuildReleaseUseCase cancelBuildReleaseUseCase(
            BuildReleaseStore releases, BuildConfigStore configs, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new CancelBuildReleaseUseCase(releases, configs, audit, unitOfWork);
    }

    @Bean
    ViewBuildReleaseUseCase viewBuildReleaseUseCase(BuildReleaseStore releases, BuildConfigStore configs) {
        return new ViewBuildReleaseUseCase(releases, configs);
    }

    @Bean
    ListBuildReleasesUseCase listBuildReleasesUseCase(
            BuildConfigStore configs, BuildRunStore runs, BuildReleaseStore releases) {
        return new ListBuildReleasesUseCase(configs, runs, releases);
    }

    @Bean
    ViewBuildReleaseStepsUseCase viewBuildReleaseStepsUseCase(
            BuildReleaseStore releases, BuildConfigStore configs, BuildReleaseStepStore steps) {
        return new ViewBuildReleaseStepsUseCase(releases, configs, steps);
    }

    @Bean
    BuildCronScheduler buildCronScheduler(
            BuildConfigStore configs,
            BuildScheduleStore schedules,
            StartBuildRunUseCase start,
            GitRepositoryStore repositories,
            GitRepositoryCipher cipher,
            BuildRunStore runs,
            BuildGateway gateway,
            com.lightningpom.core.identity.TenantStore tenants,
            com.lightningpom.core.build.BuildHookStore hooks,
            Clock clock,
            com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics metrics) {
        return new BuildCronScheduler(
                configs, schedules, start, repositories, cipher, runs, gateway, tenants, hooks, clock, metrics);
    }

    @Bean
    DeleteBuildConfigUseCase deleteBuildConfigUseCase(
            BuildConfigStore configs, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new DeleteBuildConfigUseCase(configs, audit, unitOfWork);
    }
}

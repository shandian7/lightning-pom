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

import com.lightningpom.asset.controlplane.application.CommandBatchDispatcher;
import com.lightningpom.asset.controlplane.application.CommandBatchService;
import com.lightningpom.asset.core.command.CommandBatchStore;
import com.lightningpom.asset.core.command.CommandRunStore;
import com.lightningpom.asset.core.script.ScriptRunStore;
import com.lightningpom.asset.core.script.ScriptStore;
import com.lightningpom.asset.core.usecase.CreateScriptTriggerUseCase;
import com.lightningpom.asset.core.usecase.CreateScriptUseCase;
import com.lightningpom.asset.core.usecase.DeleteScriptUseCase;
import com.lightningpom.asset.core.usecase.ListScriptRunsUseCase;
import com.lightningpom.asset.core.usecase.ListScriptTriggersUseCase;
import com.lightningpom.asset.core.usecase.ListScriptsUseCase;
import com.lightningpom.asset.core.usecase.RevokeScriptTriggerUseCase;
import com.lightningpom.asset.core.usecase.RunScriptUseCase;
import com.lightningpom.asset.core.usecase.StartCommandRunUseCase;
import com.lightningpom.asset.core.usecase.UpdateScriptUseCase;
import com.lightningpom.asset.core.usecase.ViewCommandRunUseCase;
import com.lightningpom.controlplane.application.VirtualThreadCommandRunExecutor;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.asset.AssetSecretCipher;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.command.CommandRunExecutor;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.port.RunningCommandStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.script.ScriptTriggerStore;
import com.lightningpom.core.security.CommandGuardPolicy;
import com.lightningpom.core.security.PermissionResolver;
import com.lightningpom.core.usecase.AbortCommandUseCase;
import com.lightningpom.core.usecase.DispatchCommandUseCase;
import com.lightningpom.core.usecase.ListRunningCommandsUseCase;
import com.lightningpom.core.usecase.ReadFiledAbortUseCase;
import com.lightningpom.core.variable.TenantVariableResolver;
import java.time.Clock;
import java.util.Arrays;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The command channel's use cases and stored scripts, wired to the access gateway's internal command door. */
@Configuration(proxyBeanMethods = false)
public class ScriptConfiguration {

    @Bean
    ReadFiledAbortUseCase readFiledAbortUseCase(CommandAbortStore aborts) {
        return new ReadFiledAbortUseCase(aborts);
    }

    @Bean
    ListRunningCommandsUseCase listRunningCommandsUseCase(RunningCommandStore running, AgentStore agents) {
        return new ListRunningCommandsUseCase(running, agents);
    }

    @Bean
    AbortCommandUseCase abortCommandUseCase(
            AgentStore agents,
            CommandGateway commands,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new AbortCommandUseCase(agents, commands, audit, unitOfWork, auditGaps);
    }

    /**
     * The deployment's optional deny policy (P2#15). Off by default: an empty list means no argv is refused.
     * A comma-separated list opts in to a speed bump against a mistyped dangerous literal - explicitly not a
     * security boundary, since anything with a shell can reconstitute a denied command.
     */
    @Bean
    CommandGuardPolicy commandGuardPolicy(
            @Value("${lightningpom.command.guard-enabled:false}") boolean enabled,
            @Value("${lightningpom.command.denied-argv:}") String deniedArgv) {
        return new CommandGuardPolicy(
                enabled,
                Arrays.stream(deniedArgv.split(","))
                        .map(String::trim)
                        .filter(entry -> !entry.isEmpty())
                        .toList());
    }

    @Bean
    DispatchCommandUseCase dispatchCommandUseCase(
            AgentStore agents,
            CommandGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps,
            CommandGuardPolicy commandGuardPolicy) {
        return new DispatchCommandUseCase(agents, gateway, audit, unitOfWork, auditGaps, commandGuardPolicy);
    }

    /** One virtual thread per run: the wait is on a socket, not on a platform thread. */
    @Bean(destroyMethod = "close")
    CommandRunExecutor commandRunExecutor(@Value("${lightningpom.command.max-running:256}") int maxRunning) {
        return new VirtualThreadCommandRunExecutor(maxRunning);
    }

    @Bean
    CreateScriptUseCase createScriptUseCase(ScriptStore scripts, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new CreateScriptUseCase(scripts, audit, unitOfWork);
    }

    @Bean
    ListScriptsUseCase listScriptsUseCase(ScriptStore scripts) {
        return new ListScriptsUseCase(scripts);
    }

    @Bean
    UpdateScriptUseCase updateScriptUseCase(ScriptStore scripts, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new UpdateScriptUseCase(scripts, audit, unitOfWork);
    }

    @Bean
    DeleteScriptUseCase deleteScriptUseCase(
            ScriptStore scripts, ScriptTriggerStore triggers, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new DeleteScriptUseCase(scripts, triggers, audit, unitOfWork);
    }

    @Bean
    RunScriptUseCase runScriptUseCase(
            ScriptStore scripts,
            ScriptRunStore runs,
            AssetStore assets,
            AssetSecretCipher cipher,
            DispatchCommandUseCase dispatch,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps,
            CommandRunStore commandRuns,
            CommandRunExecutor commandRunExecutor,
            TenantVariableResolver tenantVariables) {
        return new RunScriptUseCase(
                scripts,
                runs,
                assets,
                cipher,
                dispatch,
                audit,
                unitOfWork,
                auditGaps,
                commandRuns,
                commandRunExecutor,
                tenantVariables);
    }

    @Bean
    CommandBatchService commandBatchService(
            CommandBatchStore batches,
            ScriptStore scripts,
            AgentStore agents,
            RunScriptUseCase runScript,
            CommandRunStore runs,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AbortCommandUseCase abortCommand) {
        return new CommandBatchService(batches, scripts, agents, runScript, runs, audit, unitOfWork, abortCommand);
    }

    @Bean
    CommandBatchDispatcher commandBatchDispatcher(
            CommandBatchStore batches,
            ScriptStore scripts,
            RunScriptUseCase runScript,
            CommandRunStore runs,
            PermissionResolver permissions,
            com.lightningpom.asset.client.UserDirectory users,
            Clock clock,
            com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics metrics) {
        return new CommandBatchDispatcher(batches, scripts, runScript, runs, permissions, users, clock, metrics);
    }

    @Bean
    ListScriptRunsUseCase listScriptRunsUseCase(ScriptStore scripts, ScriptRunStore runs) {
        return new ListScriptRunsUseCase(scripts, runs);
    }

    @Bean
    CreateScriptTriggerUseCase createScriptTriggerUseCase(
            ScriptStore scripts, ScriptTriggerStore triggers, AgentStore agents) {
        return new CreateScriptTriggerUseCase(scripts, triggers, agents);
    }

    @Bean
    ListScriptTriggersUseCase listScriptTriggersUseCase(ScriptStore scripts, ScriptTriggerStore triggers) {
        return new ListScriptTriggersUseCase(scripts, triggers);
    }

    @Bean
    RevokeScriptTriggerUseCase revokeScriptTriggerUseCase(ScriptStore scripts, ScriptTriggerStore triggers) {
        return new RevokeScriptTriggerUseCase(scripts, triggers);
    }

    @Bean
    StartCommandRunUseCase startCommandRunUseCase(
            AgentStore agents,
            DispatchCommandUseCase dispatch,
            CommandRunStore runs,
            CommandRunExecutor executor,
            Clock clock) {
        return new StartCommandRunUseCase(agents, dispatch, runs, executor, clock);
    }

    @Bean
    ViewCommandRunUseCase viewCommandRunUseCase(CommandRunStore runs) {
        return new ViewCommandRunUseCase(runs);
    }
}

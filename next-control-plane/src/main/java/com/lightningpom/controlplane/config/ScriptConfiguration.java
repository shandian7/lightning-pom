package com.lightningpom.controlplane.config;

import com.lightningpom.controlplane.application.CommandBatchDispatcher;
import com.lightningpom.controlplane.application.CommandBatchService;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.asset.AssetSecretCipher;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.command.CommandBatchStore;
import com.lightningpom.core.command.CommandRunExecutor;
import com.lightningpom.core.command.CommandRunStore;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.script.ScriptRunStore;
import com.lightningpom.core.script.ScriptStore;
import com.lightningpom.core.script.ScriptTriggerStore;
import com.lightningpom.core.security.PermissionResolver;
import com.lightningpom.core.usecase.AbortCommandUseCase;
import com.lightningpom.core.usecase.CreateScriptTriggerUseCase;
import com.lightningpom.core.usecase.CreateScriptUseCase;
import com.lightningpom.core.usecase.DeleteScriptUseCase;
import com.lightningpom.core.usecase.DispatchCommandUseCase;
import com.lightningpom.core.usecase.ListScriptRunsUseCase;
import com.lightningpom.core.usecase.ListScriptTriggersUseCase;
import com.lightningpom.core.usecase.ListScriptsUseCase;
import com.lightningpom.core.usecase.RevokeScriptTriggerUseCase;
import com.lightningpom.core.usecase.RunScriptTriggerUseCase;
import com.lightningpom.core.usecase.RunScriptUseCase;
import com.lightningpom.core.usecase.UpdateScriptUseCase;
import com.lightningpom.core.variable.TenantVariableResolver;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Script wiring: the use cases that decide who may read and write the library. The store itself lives with
 * the other JDBC adapters in {@code PersistenceConfiguration}, the same split the asset registry uses.
 */
@Configuration(proxyBeanMethods = false)
public class ScriptConfiguration {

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
            UserStore users,
            Clock clock,
            com.lightningpom.controlplane.observation.ControlPlaneMetrics metrics) {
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

    /**
     * The public door's use case. It is the only caller of {@code RunScriptUseCase.start} that has no
     * session: the token names the row, and the row names the account whose permissions are reloaded.
     */
    @Bean
    RunScriptTriggerUseCase runScriptTriggerUseCase(
            ScriptTriggerStore triggers,
            ScriptStore scripts,
            PermissionResolver permissions,
            UserStore users,
            TenantStore tenants,
            RunScriptUseCase runScript,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new RunScriptTriggerUseCase(
                triggers, scripts, permissions, users, tenants, runScript, audit, unitOfWork, auditGaps);
    }
}

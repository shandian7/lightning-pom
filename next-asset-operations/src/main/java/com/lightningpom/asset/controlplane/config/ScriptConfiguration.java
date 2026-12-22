package com.lightningpom.asset.controlplane.config;

import com.lightningpom.controlplane.application.VirtualThreadCommandRunExecutor;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.command.CommandRunExecutor;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.port.RunningCommandStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.CommandGuardPolicy;
import com.lightningpom.core.usecase.AbortCommandUseCase;
import com.lightningpom.core.usecase.DispatchCommandUseCase;
import com.lightningpom.core.usecase.ListRunningCommandsUseCase;
import com.lightningpom.core.usecase.ReadFiledAbortUseCase;
import java.util.Arrays;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The command channel's use cases, wired to the access gateway's internal command door. */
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
}

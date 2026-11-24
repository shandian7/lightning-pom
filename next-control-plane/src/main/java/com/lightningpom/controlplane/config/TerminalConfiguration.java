package com.lightningpom.controlplane.config;

import com.lightningpom.controlplane.terminal.TerminalRegistry;
import com.lightningpom.controlplane.terminal.TerminalWebSocketHandler;
import com.lightningpom.core.asset.AssetSecretCipher;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.terminal.TerminalTicketStore;
import com.lightningpom.core.usecase.IssueTerminalTicketUseCase;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Terminal wiring. The limits are per instance and configured here; the design note says so instead of
 * pretending the number is fleet-wide.
 */
@Configuration(proxyBeanMethods = false)
public class TerminalConfiguration {

    @Bean
    TerminalRegistry terminalRegistry(
            @Value("${lightningpom.terminal.max-per-user:2}") int maxPerUser,
            @Value("${lightningpom.terminal.max-per-tenant:8}") int maxPerTenant) {
        return new TerminalRegistry(maxPerUser, maxPerTenant);
    }

    @Bean
    IssueTerminalTicketUseCase issueTerminalTicketUseCase(
            AssetStore assets, TerminalTicketStore tickets, TerminalRegistry registry) {
        return new IssueTerminalTicketUseCase(assets, tickets, registry);
    }

    @Bean
    TerminalWebSocketHandler terminalWebSocketHandler(
            AssetStore assets,
            AssetSecretCipher cipher,
            TerminalTicketStore tickets,
            TerminalRegistry registry,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            SessionRegistry sessions,
            TenantStore tenants,
            @Value("${lightningpom.terminal.idle-timeout-seconds:600}") long idleTimeoutSeconds,
            @Value("${lightningpom.terminal.max-duration-seconds:14400}") long maxDurationSeconds) {
        return new TerminalWebSocketHandler(
                assets,
                cipher,
                tickets,
                registry,
                audit,
                unitOfWork,
                sessions,
                tenants,
                Duration.ofSeconds(idleTimeoutSeconds),
                Duration.ofSeconds(maxDurationSeconds));
    }
}

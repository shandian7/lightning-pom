package com.lightningpom.controlplane.config;

import com.lightningpom.controlplane.application.AgentUpgradeExpiryScheduler;
import com.lightningpom.controlplane.application.ChannelAgentUpgradePackage;
import com.lightningpom.controlplane.observation.ControlPlaneMetrics;
import com.lightningpom.controlplane.session.AgentSessionHandler;
import com.lightningpom.controlplane.session.WebSocketAgentUpgradeGateway;
import com.lightningpom.core.agent.AgentLabelStore;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.agent.AgentUpgradeStore;
import com.lightningpom.core.agent.UpgradeCohort;
import com.lightningpom.core.agent.UpgradeRolloutPolicy;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.AgentUpgradeGateway;
import com.lightningpom.core.port.AgentUpgradePackageSource;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.system.ReleaseChannel;
import com.lightningpom.core.system.ReleasePackageStore;
import com.lightningpom.core.system.UpgradePackage;
import com.lightningpom.core.usecase.AgentUpgradePrecheckUseCase;
import com.lightningpom.core.usecase.AgentUpgradeStartUseCase;
import com.lightningpom.core.usecase.AgentUpgradeTargetUseCase;
import com.lightningpom.core.usecase.ExpireStaleAgentUpgradesUseCase;
import com.lightningpom.core.usecase.ListAgentUpgradesUseCase;
import com.lightningpom.core.usecase.ListFleetAgentsUseCase;
import com.lightningpom.infra.jdbc.agent.JdbcAgentUpgradeStore;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

/** Wiring for signed agent upgrades (M15-10). A blank package path leaves the feature refused at precheck. */
@Configuration(proxyBeanMethods = false)
public class AgentUpgradeConfiguration {

    @Bean
    AgentUpgradeStore agentUpgradeStore(JdbcTemplate jdbc) {
        return new JdbcAgentUpgradeStore(jdbc);
    }

    /**
     * The agent package now comes from the same release channel as the platform's own upgrade: the newest
     * agent release supplies version, bytes and signature. There is no configured package path any more -
     * the operator checks for updates and starts one, never points at a file.
     */
    @Bean
    AgentUpgradePackageSource agentUpgradePackages(
            ReleaseChannel channel,
            ReleasePackageStore packages,
            @Value("${lightningpom.agent.upgrade-public-key:}") String publicKey,
            @Value("${lightningpom.agent.min-version:}") String minVersion,
            @Value("${lightningpom.transfer.spool:}") String spool) {
        Path spoolDirectory = spool.isBlank()
                ? Path.of(System.getProperty("java.io.tmpdir"), "lightningpom-agent-upgrade")
                : Path.of(spool).resolve("agent-upgrade");
        return new ChannelAgentUpgradePackage(
                channel, packages, spoolDirectory, UpgradePackage.parseTrust(publicKey), minVersion);
    }

    /**
     * The observation window (M15-10). An attempt that has been applying longer than this is given up on by
     * the scheduler - the control plane records the failure, and does not roll the machine back, because a
     * version that is broken and a network that is jittering look the same from here.
     */
    @Bean
    Duration agentUpgradeObservationWindow(@Value("${lightningpom.agent.upgrade-timeout-seconds:180}") long seconds) {
        return Duration.ofSeconds(Math.max(1, seconds));
    }

    @Bean
    AgentUpgradeExpiryScheduler agentUpgradeExpiryScheduler(
            ExpireStaleAgentUpgradesUseCase expirer,
            Duration agentUpgradeObservationWindow,
            Clock clock,
            ControlPlaneMetrics metrics) {
        return new AgentUpgradeExpiryScheduler(expirer, agentUpgradeObservationWindow, clock, metrics);
    }

    @Bean
    ExpireStaleAgentUpgradesUseCase expireStaleAgentUpgradesUseCase(AgentUpgradeStore upgrades, TenantStore tenants) {
        return new ExpireStaleAgentUpgradesUseCase(upgrades, tenants);
    }

    @Bean
    AgentUpgradeGateway agentUpgradeGateway(AgentSessionHandler handler, Duration agentUpgradeObservationWindow) {
        return new WebSocketAgentUpgradeGateway(
                handler, Duration.ofSeconds(30), agentUpgradeObservationWindow, Duration.ofSeconds(30));
    }

    @Bean
    AgentUpgradePrecheckUseCase agentUpgradePrecheckUseCase(
            AgentStore agents,
            AgentUpgradeStore upgrades,
            AgentUpgradePackageSource packages,
            TenantStore tenants,
            PlatformAdminStore platformAdmins,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            @Value("${lightningpom.upgrade.agent.max-failure-rate:0.5}") double maxFailureRate,
            @Value("${lightningpom.upgrade.agent.min-sample:5}") int minSample,
            @Value("${lightningpom.upgrade.agent.cohort-label:}") String cohortLabel,
            AgentLabelStore labels) {
        return new AgentUpgradePrecheckUseCase(
                agents,
                upgrades,
                packages,
                tenants,
                platformAdmins,
                audit,
                unitOfWork,
                new UpgradeRolloutPolicy(maxFailureRate, minSample),
                UpgradeCohort.parse(cohortLabel),
                labels);
    }

    @Bean
    AgentUpgradeTargetUseCase agentUpgradeTargetUseCase(
            AgentStore agents,
            AgentUpgradePackageSource packages,
            TenantStore tenants,
            PlatformAdminStore platformAdmins) {
        return new AgentUpgradeTargetUseCase(agents, packages, tenants, platformAdmins);
    }

    @Bean
    AgentUpgradeStartUseCase agentUpgradeStartUseCase(
            AgentStore agents,
            AgentUpgradeStore upgrades,
            AgentUpgradePackageSource packages,
            TenantStore tenants,
            PlatformAdminStore platformAdmins,
            AgentUpgradeGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter gaps) {
        return new AgentUpgradeStartUseCase(
                agents, upgrades, packages, tenants, platformAdmins, gateway, audit, unitOfWork, gaps);
    }

    @Bean
    ListAgentUpgradesUseCase listAgentUpgradesUseCase(
            AgentUpgradeStore upgrades, TenantStore tenants, PlatformAdminStore platformAdmins) {
        return new ListAgentUpgradesUseCase(upgrades, tenants, platformAdmins);
    }

    @Bean
    ListFleetAgentsUseCase listFleetAgentsUseCase(
            AgentStore agents, TenantStore tenants, PlatformAdminStore platformAdmins) {
        return new ListFleetAgentsUseCase(agents, tenants, platformAdmins);
    }
}

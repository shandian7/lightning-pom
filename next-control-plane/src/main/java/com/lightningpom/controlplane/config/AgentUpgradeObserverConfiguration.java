package com.lightningpom.controlplane.config;

import com.lightningpom.controlplane.application.AgentUpgradeObserver;
import com.lightningpom.controlplane.application.UpgradeJobService;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.agent.AgentUpgradeStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.port.AgentUpgradeReports;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.system.UpgradeJobStore;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** A separate configuration so attaching the observer never makes the wiring class depend on itself. */
@Configuration(proxyBeanMethods = false)
public class AgentUpgradeObserverConfiguration {

    @Bean
    AgentUpgradeReports agentUpgradeReports(
            AgentStore agents,
            AgentUpgradeStore upgrades,
            UpgradeJobStore jobs,
            UpgradeJobService jobService,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            Clock clock) {
        return new AgentUpgradeObserver(agents::findById, upgrades, jobs, jobService, audit, unitOfWork, clock);
    }
}

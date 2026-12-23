package com.lightningpom.gateway.controlplane.config;

import com.lightningpom.core.port.AgentUpgradeReports;
import com.lightningpom.gateway.controlplane.session.AgentSessionHandler;
import org.springframework.stereotype.Component;

/** Attaches the report inbox after both beans exist, without adding a bean method to a configuration class. */
@Component
public class AgentUpgradeReportAttacher {

    AgentUpgradeReportAttacher(AgentSessionHandler handler, AgentUpgradeReports reports) {
        handler.setUpgradeReports(reports);
    }
}

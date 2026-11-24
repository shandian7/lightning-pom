package com.lightningpom.controlplane.config;

import com.lightningpom.controlplane.session.AgentSessionHandler;
import com.lightningpom.core.port.AgentUpgradeReports;
import org.springframework.stereotype.Component;

/** Attaches the report inbox after both beans exist, without adding a bean method to a configuration class. */
@Component
public class AgentUpgradeReportAttacher {

    AgentUpgradeReportAttacher(AgentSessionHandler handler, AgentUpgradeReports reports) {
        handler.setUpgradeReports(reports);
    }
}

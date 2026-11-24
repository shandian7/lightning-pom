package com.lightningpom.core.port;

import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.protocol.AgentUpgradeProgress;
import com.lightningpom.protocol.AgentUpgradeReport;

/** The inbox for an agent's upgrade phases, including reports that arrive after a restart (M15-10). */
public interface AgentUpgradeReports {

    void report(AgentRecord agent, AgentUpgradeReport report);

    /** Byte-level progress inside one attempt; folded into the job shell, never into the ledger's state. */
    void progress(AgentRecord agent, AgentUpgradeProgress progress);

    /** Called on HELLO: a machine that reconnects at the target version has completed the upgrade. */
    void versionSeen(AgentRecord agent, String version);
}

package com.lightningpom.core.port;

import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.protocol.AgentUpgradeApplyAck;
import com.lightningpom.protocol.AgentUpgradeOffer;
import com.lightningpom.protocol.AgentUpgradeOfferAck;
import com.lightningpom.protocol.AgentUpgradeReport;

/** The live upgrade conversation with one agent: offer, package bytes, apply (M15-10). */
public interface AgentUpgradeGateway {

    AgentUpgradeOfferAck offer(AgentRecord agent, AgentUpgradeOffer offer);

    /** Pushes the package and waits for the agent's STAGED report after its own digest/signature checks. */
    AgentUpgradeReport push(AgentRecord agent, AgentUpgradeOffer offer, byte[] packageBytes);

    AgentUpgradeApplyAck apply(AgentRecord agent, String upgradeId);
}

package com.lightningpom.protocol;

/**
 * Frame 85: the control plane tells the agent to install the package it already staged and verified (M15-10).
 * The second phase is deliberate: a bad signature or a cancel stops at STAGED without touching the running
 * agent, and only this frame crosses the point of no return. The agent writes the helper, answers, and exits.
 */
public record AgentUpgradeApply(String upgradeId) {

    public AgentUpgradeApply {
        if (upgradeId == null || upgradeId.isBlank() || upgradeId.length() > AgentUpgradeOffer.MAX_ID_CHARS) {
            throw new IllegalArgumentException("upgradeId is required and bounded");
        }
    }
}

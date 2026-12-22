package com.lightningpom.protocol;

/**
 * Frame 83: the agent's answer to an offer (M15-10), before any package byte moves. A refusal names the
 * agent's own reason — no local anchor, a key copy that does not match it, no helper for this platform, a
 * version below the floor — because only the machine can tell those apart, and a cheap refusal here is the
 * whole point of deciding at the open.
 */
public record AgentUpgradeOfferAck(String upgradeId, boolean accepted, String reason) {

    public static final int MAX_REASON_CHARS = 256;

    public AgentUpgradeOfferAck {
        if (upgradeId == null || upgradeId.isBlank() || upgradeId.length() > AgentUpgradeOffer.MAX_ID_CHARS) {
            throw new IllegalArgumentException("upgradeId is required and bounded");
        }
        reason = reason == null ? "" : reason;
        if (reason.length() > MAX_REASON_CHARS) {
            throw new IllegalArgumentException("reason is too long");
        }
        WireText.requireNoControl(reason, "reason");
    }

    public static AgentUpgradeOfferAck accept(String upgradeId) {
        return new AgentUpgradeOfferAck(upgradeId, true, "");
    }

    public static AgentUpgradeOfferAck refuse(String upgradeId, String reason) {
        return new AgentUpgradeOfferAck(upgradeId, false, reason);
    }
}

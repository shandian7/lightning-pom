package com.lightningpom.protocol;

import java.util.Objects;

/**
 * Frame 84: the agent reports one upgrade phase (M15-10). Sent once after the package verifies (STAGED), and
 * again after a restart carrying whatever the helper's result file recorded (ROLLED_BACK / LOCAL_FAILED), so
 * the control plane reads the helper's own outcome instead of inferring it from a version that did not move.
 */
public record AgentUpgradeReport(String upgradeId, AgentUpgradePhase phase, String reason) {

    public static final int MAX_REASON_CHARS = 256;

    public AgentUpgradeReport {
        if (upgradeId == null || upgradeId.isBlank() || upgradeId.length() > AgentUpgradeOffer.MAX_ID_CHARS) {
            throw new IllegalArgumentException("upgradeId is required and bounded");
        }
        Objects.requireNonNull(phase, "phase");
        reason = reason == null ? "" : reason;
        if (reason.length() > MAX_REASON_CHARS) {
            throw new IllegalArgumentException("reason is too long");
        }
        WireText.requireNoControl(reason, "reason");
    }

    public static AgentUpgradeReport staged(String upgradeId) {
        return new AgentUpgradeReport(upgradeId, AgentUpgradePhase.STAGED, "");
    }
}

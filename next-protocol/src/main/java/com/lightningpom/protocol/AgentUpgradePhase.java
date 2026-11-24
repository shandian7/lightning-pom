package com.lightningpom.protocol;

/**
 * What an agent reports about one upgrade attempt (M15-10), frame 84.
 *
 * <p>{@code STAGED} means the package landed and verified against the local anchor but the running agent is
 * untouched — the two-phase shape lets a bad signature or a cancel stop here. {@code ROLLED_BACK} and
 * {@code LOCAL_FAILED} are read from the helper's result file after the agent restarts, so the control plane
 * learns the helper's own outcome rather than guessing it from a version that did not move.
 */
public enum AgentUpgradePhase {
    STAGED,
    ROLLED_BACK,
    LOCAL_FAILED
}

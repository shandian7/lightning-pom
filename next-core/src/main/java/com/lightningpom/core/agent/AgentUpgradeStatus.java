package com.lightningpom.core.agent;

/** The lifecycle of one signed agent upgrade (M15-10). */
public enum AgentUpgradeStatus {
    PRECHECKED,
    STAGED,
    APPLYING,
    SUCCEEDED,
    FAILED,
    ROLLED_BACK
}

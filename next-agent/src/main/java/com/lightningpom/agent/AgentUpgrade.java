package com.lightningpom.agent;

/** Upgrade-channel settings of one agent process. */
public record AgentUpgrade(String upgradePublicKey, boolean allowDowngrade) {}

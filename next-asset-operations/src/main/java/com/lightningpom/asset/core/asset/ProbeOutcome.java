package com.lightningpom.asset.core.asset;

/** What a probe found, and whether this probe was the one that pinned the fingerprint. */
public record ProbeOutcome(String hostKeyFingerprint, boolean pinnedNow) {}

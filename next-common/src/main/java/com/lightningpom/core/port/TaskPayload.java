package com.lightningpom.core.port;

import com.lightningpom.core.asset.SealedSecret;

/** Sealed payload/result and failure kind of one session task. */
public record TaskPayload(SealedSecret payload, SealedSecret result, AgentSessionTaskStore.FailureKind failure) {}

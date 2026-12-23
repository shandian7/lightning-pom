package com.lightningpom.asset.core.service;

import com.lightningpom.protocol.ServiceRunMode;
import java.util.UUID;

/** Which agent/name/mode a service draft targets. */
public record ServiceDraftIdentity(UUID agentId, String name, ServiceRunMode runMode) {}

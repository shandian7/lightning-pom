package com.lightningpom.observability.core.alert;

import com.lightningpom.core.TenantId;
import java.util.UUID;

/** Which rule this is: identity, name, type and severity. */
public record AlertRuleIdentity(UUID id, TenantId tenant, String name, AlertRuleType type, AlertSeverity severity) {}

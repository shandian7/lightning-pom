package com.lightningpom.observability.core.alert;

import java.util.List;
import java.util.UUID;

/** The owners and notification channels attached to one rule. */
public record AlertRuleAudience(List<UUID> ownerIds, List<UUID> channelIds) {}

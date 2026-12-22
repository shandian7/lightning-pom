package com.lightningpom.observability.core.alert;

import com.lightningpom.core.TenantId;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** The one membership read a rule needs; production binds it to UserStore, tests to a lambda. */
@FunctionalInterface
public interface AlertRuleMembership {

    Set<UUID> membersAmong(TenantId tenant, List<UUID> userIds);
}

package com.lightningpom.observability.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.observability.core.alert.AlertRule;
import com.lightningpom.observability.core.alert.AlertRuleStore;

/** Lists the tenant's rules. A read, so no audit row. */
public final class ListAlertRulesUseCase {

    public static final Action ACTION = Action.READ_ALERTS;

    private final AlertRuleStore rules;

    public ListAlertRulesUseCase(AlertRuleStore rules) {
        this.rules = rules;
    }

    public PageResult<AlertRule> page(Principal caller, TenantId tenant, PageRequest request) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        return rules.page(tenant, request);
    }
}

package com.lightningpom.observability.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.alert.AlertRuleNotFoundException;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.observability.core.alert.AlertPredicates;
import com.lightningpom.observability.core.alert.AlertRule;
import com.lightningpom.observability.core.alert.AlertRulePreview;
import com.lightningpom.observability.core.alert.AlertRuleStore;
import com.lightningpom.observability.core.alert.AlertSnapshot;
import com.lightningpom.observability.core.alert.AlertSnapshotSource;
import java.time.Instant;
import java.util.UUID;

/** The operator's dry run: same predicates as the evaluator, no state and no event. */
public final class PreviewAlertRuleUseCase {

    public static final Action ACTION = Action.READ_ALERTS;

    private final AlertRuleStore rules;
    private final AlertSnapshotSource snapshots;

    public PreviewAlertRuleUseCase(AlertRuleStore rules, AlertSnapshotSource snapshots) {
        this.rules = rules;
        this.snapshots = snapshots;
    }

    public AlertRulePreview preview(Principal caller, TenantId tenant, UUID ruleId, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        AlertRule rule = rules.find(tenant, ruleId).orElseThrow(() -> new AlertRuleNotFoundException("no such rule"));
        AlertSnapshot snapshot = snapshots.build(tenant, now);
        return new AlertRulePreview(
                rule.id(), now, snapshot.completeFor(rule.type()), AlertPredicates.evaluate(rule, snapshot));
    }
}

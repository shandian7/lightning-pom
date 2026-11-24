package com.lightningpom.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.alert.AlertPredicates;
import com.lightningpom.core.alert.AlertRule;
import com.lightningpom.core.alert.AlertRuleNotFoundException;
import com.lightningpom.core.alert.AlertRulePreview;
import com.lightningpom.core.alert.AlertRuleStore;
import com.lightningpom.core.alert.AlertSnapshot;
import com.lightningpom.core.alert.AlertSnapshotSource;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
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

package com.lightningpom.core.usecase;

import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.variable.TenantVariableStore;
import java.time.Instant;

/**
 * Removes one tenant variable (M15-5).
 *
 * <p>The answer says whether this call removed the row, so a console can tell "deleted" from "already gone"
 * without a second read. The audit row is written either way: a delete of a name that no longer exists is still
 * an operator's attempt to remove configuration, and the chain is where that intent belongs.
 */
public final class DeleteTenantVariableUseCase {

    public static final String ACTION = "identity.tenant.variable.delete";

    private final TenantVariableStore store;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public DeleteTenantVariableUseCase(TenantVariableStore store, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.store = store;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public boolean delete(Principal caller, String key, Instant now) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_TENANT_VARIABLES, caller.tenant());
        return unitOfWork.run(() -> {
            boolean removed = store.delete(caller.tenant(), key);
            audit.append(AuditEvent.of(
                    caller.tenant(),
                    caller.id(),
                    ACTION,
                    AuditTargets.TENANT_VARIABLE,
                    AuditDetails.of("variable", key, "removed", removed),
                    now));
            return removed;
        });
    }
}

package com.lightningpom.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.terminal.TerminalSessionCloser;
import java.time.Instant;

/** Suspends or restores a tenant; the login path and every authenticated request read this state. */
public final class SetTenantStatusUseCase {

    public static final String VERB = "platform.tenant.status";

    private final TenantStore tenants;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final PlatformAdminStore admins;
    private final TerminalSessionCloser terminals;

    public SetTenantStatusUseCase(
            TenantStore tenants,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            PlatformAdminStore admins,
            TerminalSessionCloser terminals) {
        this.tenants = tenants;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.admins = admins;
        this.terminals = terminals;
    }

    public void set(Principal caller, TenantId tenant, String status, Instant now) {
        ListPlatformTenantsUseCase.requirePlatformAdmin(caller, admins);
        TenantStatus wanted;
        try {
            wanted = TenantStatus.valueOf(status);
        } catch (RuntimeException bad) {
            throw new IllegalArgumentException("status must be ACTIVE or SUSPENDED");
        }
        unitOfWork.run(() -> {
            tenants.setStatus(tenant, wanted);
            audit.append(AuditEvent.of(
                    caller.tenant(),
                    caller.id(),
                    VERB,
                    AuditTargets.TENANT + tenant,
                    AuditDetails.of("status", wanted.name()),
                    now));
            return null;
        });
        if (wanted == TenantStatus.SUSPENDED) {
            terminals.closeTenant(tenant, "tenant_suspended");
        }
    }
}

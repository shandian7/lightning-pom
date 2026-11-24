package com.lightningpom.core.usecase;

import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.LastPlatformAdminException;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.PlatformAdminUserNotFoundException;
import com.lightningpom.core.security.Principal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** The platform administrator list, deliberately not a tenant role. */
public final class ManagePlatformAdminsUseCase {

    public static final String GRANT = "platform.admin.grant";
    public static final String REVOKE = "platform.admin.revoke";

    private final PlatformAdminStore admins;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public ManagePlatformAdminsUseCase(PlatformAdminStore admins, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.admins = admins;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public List<UUID> list(Principal caller) {
        requireAdmin(caller);
        return admins.list();
    }

    public void grant(Principal caller, UUID userId, Instant now) {
        requireAdmin(caller);
        unitOfWork.run(() -> {
            admins.grant(userId, caller.id(), now);
            audit.append(AuditEvent.of(
                    caller.tenant(),
                    caller.id(),
                    GRANT,
                    AuditTargets.USER + userId,
                    AuditDetails.of("subject", "platform-admin"),
                    now));
            return null;
        });
    }

    public void revoke(Principal caller, UUID userId, Instant now) {
        requireAdmin(caller);
        if (!admins.exists(userId)) {
            throw new PlatformAdminUserNotFoundException("no platform administrator with id " + userId);
        }
        if (admins.count() <= 1) {
            throw new LastPlatformAdminException("the last platform administrator cannot be removed");
        }
        unitOfWork.run(() -> {
            admins.revoke(userId);
            audit.append(AuditEvent.of(
                    caller.tenant(),
                    caller.id(),
                    REVOKE,
                    AuditTargets.USER + userId,
                    AuditDetails.of("subject", "platform-admin"),
                    now));
            return null;
        });
    }

    private void requireAdmin(Principal caller) {
        if (!admins.exists(UUID.fromString(caller.id()))) {
            throw new AuthorizationException("principal " + caller.id() + " is not a platform administrator");
        }
    }
}

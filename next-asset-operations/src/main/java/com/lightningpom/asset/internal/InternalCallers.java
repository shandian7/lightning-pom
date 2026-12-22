package com.lightningpom.asset.internal;

import com.lightningpom.asset.client.RemoteCall;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RolePolicy;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.http.HttpHeaders;

/**
 * The caller of an internal call, and the authority the call runs under.
 *
 * <p>A service-to-service call has no session, so the calling service states who it stands for in headers
 * and this side turns that into a principal. The roles travel with the identity because the owner of the
 * work is the one that decides: a report folded in on behalf of an account that may not touch this tenant's
 * machines is refused here rather than at the caller.
 *
 * <p>The authority is bound from the roles the caller states, which is the platform's own grant table applied
 * to a forwarded identity. That is only as trustworthy as the network the call came over, which is why these
 * are internal routes.
 */
final class InternalCallers {

    private InternalCallers() {}

    /** The account the call stands for, read from the headers the calling service set. */
    static Principal principal(HttpHeaders headers) {
        String tenant = headers.getFirst(RemoteCall.TENANT_HEADER);
        String user = headers.getFirst(RemoteCall.USER_HEADER);
        if (tenant == null || tenant.isBlank() || user == null || user.isBlank()) {
            throw new IllegalArgumentException("an internal call must carry the caller's tenant and account");
        }
        return new Principal(user, TenantId.parse(tenant), roles(headers));
    }

    private static Set<Role> roles(HttpHeaders headers) {
        Set<Role> roles = new LinkedHashSet<>();
        String names = headers.getFirst(RemoteCall.ROLES_HEADER);
        if (names == null || names.isBlank()) {
            return roles;
        }
        for (String name : names.split(",")) {
            if (!name.isBlank()) {
                roles.add(Role.parse(name.trim()));
            }
        }
        return roles;
    }

    /** Runs the work with the caller's own authority bound, and answers with what it produced. */
    static <T> T authorized(Principal caller, Supplier<T> work) {
        return PermissionContext.callWith(RolePolicy.legacySnapshot(caller), work);
    }

    /** Reads an id the way every other id in the platform is read: one sentence, and no echo of the text. */
    static UUID uuid(String text, String what) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException(what + " is required");
        }
        try {
            return UUID.fromString(text);
        } catch (IllegalArgumentException notAnId) {
            throw new IllegalArgumentException(what + " must be a UUID", notAnId);
        }
    }
}

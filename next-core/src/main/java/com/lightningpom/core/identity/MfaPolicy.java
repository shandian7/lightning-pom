package com.lightningpom.core.identity;

import com.lightningpom.core.security.Role;
import java.util.Set;

/**
 * Who must use a second factor.
 *
 * <p>This policy is consulted only when a deployment explicitly enables role-based enforcement. With the
 * default optional mode, enrollment belongs to the account and only a confirmed factor is challenged at sign-in.
 * When enforcement is enabled, the decision is about the roles a session stands with rather than the account.
 */
public final class MfaPolicy {

    private MfaPolicy() {}

    public static boolean requiredFor(Set<Role> roles) {
        return roles.contains(Role.OWNER) || roles.contains(Role.OPERATOR);
    }
}

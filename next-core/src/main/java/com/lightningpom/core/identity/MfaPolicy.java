package com.lightningpom.core.identity;

import com.lightningpom.core.security.Role;
import java.util.Set;

/**
 * Who must use a second factor.
 *
 * <p>The decision is about the roles a session stands with, not about the account: an OBSERVER promoted to
 * OPERATOR becomes subject to it from the next request, and an OPERATOR reduced to OBSERVER stops being
 * required. That is why the guard and the login path both ask this class rather than freezing a flag at sign-in.
 */
public final class MfaPolicy {

    private MfaPolicy() {}

    public static boolean requiredFor(Set<Role> roles) {
        return roles.contains(Role.OWNER) || roles.contains(Role.OPERATOR);
    }
}

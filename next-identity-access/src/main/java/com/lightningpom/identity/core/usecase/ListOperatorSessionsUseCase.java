package com.lightningpom.identity.core.usecase;

import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Instant;
import java.util.Objects;

/**
 * The sessions currently open in the caller's tenant.
 *
 * <p>This is a roster, not an inventory: it answers "who is signed in here", so it sits behind the same
 * OWNER-only action as the member list rather than with the reads every role may make. The rows carry no
 * credential - the token digest never leaves the store - and the names are joined from the account row the
 * roster already shows.
 *
 * <p>Only sessions used inside {@link SessionRegistry#ONLINE_WINDOW} are returned. A row older than that is a
 * session the container has already expired, or one whose instance died; showing it as online would turn the
 * one screen an operator uses to decide whether to evict into a list of ghosts.
 */
public final class ListOperatorSessionsUseCase {

    private final SessionRegistry sessions;

    public ListOperatorSessionsUseCase(SessionRegistry sessions) {
        this.sessions = Objects.requireNonNull(sessions, "sessions");
    }

    /** One page of the online roster, with SELF resolved to the caller's own sessions in SQL. */
    public PageResult<SessionRegistry.Session> page(Principal caller, Instant now, PageRequest request) {
        ResolvedScope scope = RoleBasedAuthorizer.requireRows(caller, Action.READ_SESSIONS, ResourceType.SESSION);
        return sessions.pageInTenant(
                caller.tenant(), now.minus(SessionRegistry.ONLINE_WINDOW), scope, caller.id(), request);
    }
}

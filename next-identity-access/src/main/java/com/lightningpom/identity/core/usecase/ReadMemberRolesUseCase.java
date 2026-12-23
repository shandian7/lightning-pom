package com.lightningpom.identity.core.usecase;

import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.security.RoleStore;
import java.util.List;
import java.util.UUID;

/** The role ids currently attached to one member; the UI needs this to edit the set without guessing. */
public final class ReadMemberRolesUseCase {

    private final RoleStore roles;
    private final UserStore users;

    public ReadMemberRolesUseCase(RoleStore roles, UserStore users) {
        this.roles = roles;
        this.users = users;
    }

    public List<UUID> list(Principal caller, UUID userId) {
        RoleBasedAuthorizer.require(caller, Action.READ_MEMBERSHIP, caller.tenant());
        RoleBasedAuthorizer.requireRow(
                caller, Action.READ_MEMBERSHIP, ResourceType.MEMBERSHIP, caller.tenant(), userId, userId.toString());
        if (users.rolesOf(userId, caller.tenant()).isEmpty()) {
            throw new IllegalArgumentException("that account is not a member of this tenant");
        }
        return roles.memberRoleIds(caller.tenant(), userId);
    }
}

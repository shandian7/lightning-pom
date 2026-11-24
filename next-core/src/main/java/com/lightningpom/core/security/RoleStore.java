package com.lightningpom.core.security;

import com.lightningpom.core.TenantId;
import java.util.List;
import java.util.UUID;

/** Reads tenant roles; writes arrive with the role-management slice. */
public interface RoleStore {

    List<RoleDefinition> list(TenantId tenant);

    /** The role ids currently assigned to one member; empty when the member has no dynamic roles. */
    default List<UUID> memberRoleIds(TenantId tenant, UUID userId) {
        return List.of();
    }
}

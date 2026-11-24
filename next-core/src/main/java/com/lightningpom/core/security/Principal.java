package com.lightningpom.core.security;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.Uuids;
import java.io.Serializable;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Who is asking. Machines are not principals here: an agent authenticates with its enrolled key and
 * never carries roles, so conflating the two would push machine identities through a human session
 * model.
 *
 * <p>It is {@link Serializable} because the cluster delivery keeps the signed-in security context in the
 * shared session store (Spring Session JDBC), and that store serializes every attribute value. It is also a
 * {@link java.security.Principal} whose name is the id: Spring Session indexes each session by the
 * authentication's name ({@code AbstractAuthenticationToken.getName()} returns a
 * {@code java.security.Principal}'s name), and the record's own {@code toString} - id plus tenant plus
 * roles - is wider than the framework's {@code PRINCIPAL_NAME VARCHAR(100)} column. The id is both the
 * stable and the short answer, so a session save is never refused for an over-long principal name.
 */
public record Principal(String id, TenantId tenant, Set<Role> roles) implements Serializable, java.security.Principal {

    public Principal {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenant, "tenant");
        roles = Set.copyOf(roles);
    }

    public boolean has(Role role) {
        return roles.contains(role);
    }

    /**
     * The id as the UUID it is. The record component stays a {@code String} because the same text is also the
     * session index name, the audit actor and the subject of every tenancy lookup: changing the component would
     * change the serialized session shape as well as every place that passes the id through as text. This
     * accessor is where the UUID is needed, so the parse and its refusal happen in one place instead of at each
     * use.
     *
     * @throws IllegalArgumentException when this principal's id is not a UUID, with the same sentence every other
     *     user id gets
     */
    public UUID userId() {
        return Uuids.user(id);
    }

    @Override
    public String getName() {
        return id;
    }
}

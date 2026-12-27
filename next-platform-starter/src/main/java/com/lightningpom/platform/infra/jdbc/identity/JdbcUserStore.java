/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lightningpom.platform.infra.jdbc.identity;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.LoginNameAlreadyTakenException;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.Role;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import com.lightningpom.platform.infra.jdbc.identity.rbac.TenantRbacLock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Stores users and their per-tenant roles. Reads that resolve a person before a tenant is chosen
 * (login lookup) are the documented exception to the tenant-scoped-everything rule.
 *
 * <p>The statements live in {@link IdentitySql} and the reads in {@link UserDirectoryQueries}; every constant
 * keeps a same-named alias here because the tenant-scope inventory reflects over this adapter's static String
 * fields, keyed as {@code JdbcUserStore.<name>}.
 */
public class JdbcUserStore implements UserStore {

    static final String USER_COLUMNS = IdentitySql.USER_COLUMNS;
    static final String INSERT_USER = IdentitySql.INSERT_USER;
    static final String INSERT_MEMBERSHIP = IdentitySql.INSERT_MEMBERSHIP;
    static final String SELECT_USER = IdentitySql.SELECT_USER;
    static final String SELECT_ROLES = IdentitySql.SELECT_ROLES;
    static final String DELETE_MEMBERSHIP = IdentitySql.DELETE_MEMBERSHIP;
    static final String INSERT_MEMBER_ROLE_FROM_LEGACY = IdentitySql.INSERT_MEMBER_ROLE_FROM_LEGACY;
    static final String DELETE_MEMBER_ROLES = IdentitySql.DELETE_MEMBER_ROLES;
    static final String DELETE_MEMBER_ROLES_BY_LEGACY = IdentitySql.DELETE_MEMBER_ROLES_BY_LEGACY;
    static final String MARK_MEMBER = IdentitySql.MARK_MEMBER;
    static final String DELETE_MEMBERSHIP_WITH_OWNER_GUARD = IdentitySql.DELETE_MEMBERSHIP_WITH_OWNER_GUARD;
    static final String SELECT_MEMBERSHIPS = IdentitySql.SELECT_MEMBERSHIPS;
    static final String SELECT_TENANT_MEMBERS_BASE = IdentitySql.SELECT_TENANT_MEMBERS_BASE;
    static final String SELECT_TENANT_MEMBERS = IdentitySql.SELECT_TENANT_MEMBERS;
    static final String TENANT_MEMBER_FROM = IdentitySql.TENANT_MEMBER_FROM;
    static final String COUNT_TENANT_MEMBERS = IdentitySql.COUNT_TENANT_MEMBERS;
    static final String SELECT_TENANT_MEMBER_IDS = IdentitySql.SELECT_TENANT_MEMBER_IDS;
    static final String COUNT_MEMBERSHIPS_OF = IdentitySql.COUNT_MEMBERSHIPS_OF;
    static final String COUNT_MEMBERSHIPS_OF_BY_NAME = IdentitySql.COUNT_MEMBERSHIPS_OF_BY_NAME;
    static final String COUNT_MEMBERSHIPS_IN_TENANT = IdentitySql.COUNT_MEMBERSHIPS_IN_TENANT;
    static final String SELECT_MEMBERSHIP_TENANT_IDS = IdentitySql.SELECT_MEMBERSHIP_TENANT_IDS;
    static final String SELECT_MEMBERSHIP_TENANTS = IdentitySql.SELECT_MEMBERSHIP_TENANTS;
    static final String SELECT_MEMBERSHIP_TENANTS_BY_NAME = IdentitySql.SELECT_MEMBERSHIP_TENANTS_BY_NAME;
    static final String SELECT_MEMBERSHIP_ROLES = IdentitySql.SELECT_MEMBERSHIP_ROLES;
    static final String COUNT_USERS = IdentitySql.COUNT_USERS;
    static final String UPDATE_PASSWORD = IdentitySql.UPDATE_PASSWORD;
    static final String UPDATE_PASSWORD_REQUIRING_ROTATION = IdentitySql.UPDATE_PASSWORD_REQUIRING_ROTATION;
    static final String SUSPEND_UNLESS_LAST_ACTIVE_OWNER = IdentitySql.SUSPEND_UNLESS_LAST_ACTIVE_OWNER;
    static final String REINSTATE = IdentitySql.REINSTATE;
    static final String SELECT_MEMBERS_AMONG = IdentitySql.SELECT_MEMBERS_AMONG;
    static final String BUMP_PERMISSION_VERSION = IdentitySql.BUMP_PERMISSION_VERSION;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final FullRoleInvariant fullRoles;
    private final UserDirectoryQueries directory;

    public JdbcUserStore(JdbcTemplate jdbc) {
        this(jdbc, new DataSourceTransactionManager(jdbc.getDataSource()));
    }

    public JdbcUserStore(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactionManager);
        this.fullRoles = new FullRoleInvariant(jdbc);
        this.directory = new UserDirectoryQueries(jdbc);
    }

    @Override
    public void save(UserAccount account, TenantId homeTenant, Set<Role> roles, Instant at) {
        transaction.executeWithoutResult(status -> {
            TenantRbacLock.lock(jdbc, homeTenant);
            try {
                jdbc.update(
                        INSERT_USER,
                        account.id().toString(),
                        account.loginName(),
                        account.displayName(),
                        account.passwordHash(),
                        account.origin().name(),
                        account.status().name(),
                        account.passwordChangeRequired() ? 1 : 0,
                        account.createdAt().toEpochMilli());
            } catch (DataAccessException e) {
                if (ConstraintViolations.isUniqueViolationOnLoginName(e)) {
                    throw new LoginNameAlreadyTakenException(account.loginName());
                }
                throw e;
            }

            for (Role role : roles) {
                jdbc.update(
                        INSERT_MEMBERSHIP,
                        account.id().toString(),
                        homeTenant.toString(),
                        role.name(),
                        at.toEpochMilli());
                mirrorRole(account.id(), homeTenant, role, at);
            }
            fullRoles.assertFullRoleHolderIfInitialized(homeTenant);
        });
    }

    @Override
    public Optional<UserAccount> findByLogin(String loginName) {
        return directory.findByLogin(loginName);
    }

    @Override
    public Optional<UserAccount> findById(UUID id) {
        return directory.findById(id);
    }

    @Override
    public Set<Role> rolesOf(UUID userId, TenantId tenant) {
        return directory.rolesOf(userId, tenant);
    }

    @Override
    public Map<UUID, UserAccount> findByIds(List<UUID> ids) {
        return directory.findByIds(ids);
    }

    @Override
    public Set<UUID> membersAmong(TenantId tenant, List<UUID> userIds) {
        return directory.membersAmong(tenant, userIds);
    }

    @Override
    public void addMembership(UUID userId, TenantId tenant, Set<Role> roles, Instant at) {
        transaction.executeWithoutResult(status -> {
            TenantRbacLock.lock(jdbc, tenant);
            for (Role role : roles.stream().sorted().toList()) {
                try {
                    jdbc.update(
                            INSERT_MEMBERSHIP, userId.toString(), tenant.toString(), role.name(), at.toEpochMilli());
                } catch (DataAccessException duplicate) {
                    if (!ConstraintViolations.isUniqueViolation(duplicate)) {
                        throw duplicate;
                    }
                    // The same role twice is one fact stated twice; a retry should not look like damage.
                }
                mirrorRole(userId, tenant, role, at);
            }
            fullRoles.assertFullRoleHolderIfInitialized(tenant);
        });
    }

    @Override
    public int removeRolesUnlessLastOwner(UUID userId, TenantId tenant, Set<Role> roles, Instant at) {
        return transaction.execute(status -> {
            TenantRbacLock.lock(jdbc, tenant);
            List<String> named = roles.stream().map(Role::name).sorted().toList();
            List<Object> args = new ArrayList<>();
            args.add(userId.toString());
            args.add(tenant.toString());
            args.addAll(named);
            int removed;
            if (roles.contains(Role.OWNER)) {
                // The guard's own three parameters come last, in the order the subquery reads them: whose
                // ownership is in question, in which tenant, and who does not count as the successor.
                args.add(userId.toString());
                args.add(tenant.toString());
                args.add(userId.toString());
                removed = jdbc.update(guardedJoin(DELETE_MEMBERSHIP_WITH_OWNER_GUARD, named.size()), args.toArray());
            } else {
                removed = jdbc.update(guardedJoin(DELETE_MEMBERSHIP, named.size()), args.toArray());
            }
            if (removed > 0) {
                Integer remaining = jdbc.queryForObject(
                        COUNT_MEMBERSHIPS_IN_TENANT, Integer.class, userId.toString(), tenant.toString());
                if (remaining != null && remaining == 0) {
                    // No membership means no authority in this tenant. Independent custom grants must not
                    // survive and reappear when a later legacy grant creates a fresh membership.
                    jdbc.update(DELETE_MEMBER_ROLES, tenant.toString(), userId.toString());
                } else {
                    List<String> slugs = roles.stream()
                            .map(role -> role.name().toLowerCase(Locale.ROOT))
                            .sorted()
                            .toList();
                    Object[] mirrorArgs = new Object[slugs.size() + 3];
                    mirrorArgs[0] = tenant.toString();
                    mirrorArgs[1] = userId.toString();
                    mirrorArgs[2] = tenant.toString();
                    for (int i = 0; i < slugs.size(); i++) {
                        mirrorArgs[i + 3] = slugs.get(i);
                    }
                    jdbc.update(guardedJoin(DELETE_MEMBER_ROLES_BY_LEGACY, slugs.size()), mirrorArgs);
                }
                markMember(tenant, userId, at);
                fullRoles.assertFullRoleHolderIfInitialized(tenant);
            }
            return removed;
        });
    }

    private void mirrorRole(UUID userId, TenantId tenant, Role role, Instant at) {
        jdbc.update(
                INSERT_MEMBER_ROLE_FROM_LEGACY,
                tenant.toString(),
                userId.toString(),
                at.toEpochMilli(),
                tenant.toString(),
                role.name(),
                tenant.toString(),
                userId.toString());
    }

    private void markMember(TenantId tenant, UUID userId, Instant at) {
        jdbc.update(
                MARK_MEMBER,
                tenant.toString(),
                userId.toString(),
                at.toEpochMilli(),
                tenant.toString(),
                userId.toString());
    }

    /** Fills the {@code role IN (…)} placeholder list, which is as long as the role set the caller named. */
    private static String guardedJoin(String template, int roleCount) {
        return template.replace("?roles?", String.join(", ", Collections.nCopies(roleCount, "?")));
    }

    @Override
    public void updatePassword(UUID userId, String passwordHash, Instant at) {
        jdbc.update(UPDATE_PASSWORD, passwordHash, userId.toString());
    }

    @Override
    public void updatePasswordRequiringRotation(UUID userId, String passwordHash, Instant at) {
        jdbc.update(UPDATE_PASSWORD_REQUIRING_ROTATION, passwordHash, userId.toString());
    }

    @Override
    public int suspendUnlessLastActiveOwner(UUID userId, Instant at) {
        String id = userId.toString();
        return transaction.execute(status -> {
            List<TenantId> tenants = jdbc.queryForList(SELECT_MEMBERSHIP_TENANT_IDS, String.class, id).stream()
                    .map(TenantId::parse)
                    .sorted(Comparator.comparing(TenantId::toString))
                    .toList();
            for (TenantId tenant : tenants) {
                TenantRbacLock.lock(jdbc, tenant);
            }
            // The same id three times: whose row may be written, whose ownership is being examined, and who the
            // "somebody else still active" clause has to exclude. The second is inside the derived table, which is
            // exactly where MySQL wants it.
            int updated = jdbc.update(SUSPEND_UNLESS_LAST_ACTIVE_OWNER, id, id, id);
            if (updated > 0) {
                for (TenantId tenant : tenants) {
                    fullRoles.assertFullRoleHolderIfInitialized(tenant);
                }
            }
            return updated;
        });
    }

    @Override
    public void reinstate(UUID userId, Instant at) {
        jdbc.update(REINSTATE, userId.toString());
    }

    @Override
    public List<UserStore.TenantMember> membersIn(TenantId tenant) {
        return directory.membersIn(tenant);
    }

    @Override
    public PageResult<UserStore.TenantMember> pageMembersIn(
            TenantId tenant, ResolvedScope scope, String callerId, PageRequest request) {
        return directory.pageMembersIn(tenant, scope, callerId, request);
    }

    @Override
    public List<Membership> membershipsOf(UUID userId) {
        return directory.membershipsOf(userId);
    }

    @Override
    public PageResult<Membership> pageMembershipsOf(UUID userId, PageRequest request, String query) {
        return directory.pageMembershipsOf(userId, request, query);
    }

    @Override
    public boolean hasAnyUser() {
        Integer counted = jdbc.queryForObject(COUNT_USERS, Integer.class);
        return counted != null && counted > 0;
    }

    @Override
    public void bumpPermissionVersion(TenantId tenant, UUID userId) {
        jdbc.update(BUMP_PERMISSION_VERSION, tenant.toString(), userId.toString());
    }
}

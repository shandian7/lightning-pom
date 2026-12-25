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
import com.lightningpom.platform.infra.jdbc.ScopeSql;
import com.lightningpom.platform.infra.jdbc.identity.rbac.TenantRbacLock;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Stores users and their per-tenant roles. Reads that resolve a person before a tenant is chosen
 * (login lookup) are the documented exception to the tenant-scoped-everything rule.
 */
public class JdbcUserStore implements UserStore {

    private static final String USER_COLUMNS =
            "id, login_name, display_name, password_hash, identity_source, status, password_change_required, "
                    + "created_at_epoch_millis";

    private static final String INSERT_USER =
            "INSERT INTO app_user (" + USER_COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String INSERT_MEMBERSHIP =
            "INSERT INTO app_membership (user_id, tenant_id, role, created_at_epoch_millis) VALUES (?, ?, ?, ?)";

    private static final String SELECT_USER = "SELECT " + USER_COLUMNS + " FROM app_user WHERE ";

    private static final String SELECT_ROLES = "SELECT role FROM app_membership WHERE user_id = ? AND tenant_id = ?";

    private static final String DELETE_MEMBERSHIP =
            "DELETE FROM app_membership WHERE user_id = ? AND tenant_id = ? AND role IN (?roles?)";

    private static final String INSERT_MEMBER_ROLE_FROM_LEGACY =
            "INSERT INTO member_role (tenant_id, user_id, role_id, created_at_epoch_millis)"
                    + " SELECT ?, ?, r.id, ? FROM tenant_role r"
                    + " WHERE r.tenant_id = ? AND r.slug = LOWER(?)"
                    + " AND NOT EXISTS (SELECT 1 FROM member_role m WHERE m.tenant_id = ?"
                    + " AND m.user_id = ? AND m.role_id = r.id)";

    private static final String DELETE_MEMBER_ROLES = "DELETE FROM member_role WHERE tenant_id = ? AND user_id = ?";

    private static final String DELETE_MEMBER_ROLES_BY_LEGACY =
            "DELETE FROM member_role WHERE tenant_id = ? AND user_id = ?"
                    + " AND role_id IN (SELECT id FROM tenant_role WHERE tenant_id = ? AND slug IN (?roles?))";

    private static final String MARK_MEMBER =
            "INSERT INTO tenant_member_rbac (tenant_id, user_id, marked_at_epoch_millis)"
                    + " SELECT ?, ?, ? WHERE NOT EXISTS (SELECT 1 FROM tenant_member_rbac"
                    + " WHERE tenant_id = ? AND user_id = ?)";

    /**
     * The same delete with the last-owner condition welded to it, so the whole revoke is one statement that
     * either removes the named roles or removes nothing. Why the condition has to be here rather than in a
     * preceding count is documented on the port method; {@code SnapshotOrderProbeTest} measured the difference.
     *
     * <p>Read as: refuse while this person owns this tenant and this tenant has no <em>other</em> owner who is
     * still active. The inner reference to {@code app_membership} and {@code app_user} is wrapped in a derived
     * table for the same reason as the suspend statement — MySQL will not let a subquery name the table being
     * written (error 1093), and this project keeps its adapters free of per-engine statements.
     */
    private static final String DELETE_MEMBERSHIP_WITH_OWNER_GUARD = DELETE_MEMBERSHIP
            + " AND NOT EXISTS (SELECT 1 FROM ("
            + "SELECT mine.tenant_id AS stranded_tenant FROM app_membership mine"
            + " WHERE mine.user_id = ? AND mine.role = 'OWNER' AND mine.tenant_id = ?"
            + " AND NOT EXISTS (SELECT 1 FROM app_membership holder"
            + " JOIN app_user account ON account.id = holder.user_id"
            + " WHERE holder.tenant_id = mine.tenant_id AND holder.role = 'OWNER'"
            + " AND account.status = 'ACTIVE' AND holder.user_id <> ?)"
            + ") AS strand_check WHERE strand_check.stranded_tenant IS NOT NULL)";

    private static final String SELECT_MEMBERSHIPS =
            "SELECT tenant_id, role FROM app_membership WHERE user_id = ? ORDER BY tenant_id, role";

    private static final String SELECT_TENANT_MEMBERS_BASE =
            "SELECT m.user_id, u.login_name, u.display_name, u.status, u.password_change_required,"
                    + " (f.confirmed_at_epoch_millis IS NOT NULL) AS mfa_enrolled, m.role"
                    + " FROM app_membership m"
                    + " JOIN app_user u ON u.id = m.user_id"
                    + " LEFT JOIN app_user_mfa f ON f.user_id = u.id"
                    + " WHERE m.tenant_id = ?";

    private static final String SELECT_TENANT_MEMBERS = SELECT_TENANT_MEMBERS_BASE + " ORDER BY u.login_name, m.role";

    private static final String TENANT_MEMBER_FROM =
            " FROM app_membership m JOIN app_user u ON u.id = m.user_id WHERE m.tenant_id = ?";

    private static final String COUNT_TENANT_MEMBERS = "SELECT COUNT(DISTINCT m.user_id)" + TENANT_MEMBER_FROM;

    private static final String SELECT_TENANT_MEMBER_IDS = "SELECT m.user_id" + TENANT_MEMBER_FROM;

    private static final String COUNT_MEMBERSHIPS_OF =
            "SELECT COUNT(DISTINCT tenant_id) FROM app_membership WHERE user_id = ?";

    /** The same count/page with a name filter: the roster is membership rows, the name lives on the tenant,
     *  so the filter exists in the platform_tenant row instead of shipping the whole roster. */
    private static final String COUNT_MEMBERSHIPS_OF_BY_NAME =
            "SELECT COUNT(DISTINCT m.tenant_id) FROM app_membership m"
                    + " WHERE m.user_id = ? AND EXISTS (SELECT 1 FROM tenant t"
                    + " WHERE t.id = m.tenant_id AND LOWER(t.display_name) LIKE LOWER(?) ESCAPE '\\')";

    private static final String COUNT_MEMBERSHIPS_IN_TENANT =
            "SELECT COUNT(*) FROM app_membership WHERE user_id = ? AND tenant_id = ?";

    private static final String SELECT_MEMBERSHIP_TENANT_IDS =
            "SELECT DISTINCT tenant_id FROM app_membership WHERE user_id = ?";

    private static final String SELECT_MEMBERSHIP_TENANTS =
            "SELECT DISTINCT tenant_id FROM app_membership WHERE user_id = ? ORDER BY tenant_id LIMIT ? OFFSET ?";

    private static final String SELECT_MEMBERSHIP_TENANTS_BY_NAME = "SELECT DISTINCT m.tenant_id FROM app_membership m"
            + " WHERE m.user_id = ? AND EXISTS (SELECT 1 FROM tenant t"
            + " WHERE t.id = m.tenant_id AND LOWER(t.display_name) LIKE LOWER(?) ESCAPE '\\')"
            + " ORDER BY (SELECT t2.display_name FROM tenant t2 WHERE t2.id = m.tenant_id)"
            + " LIMIT ? OFFSET ?";

    private static final String SELECT_MEMBERSHIP_ROLES =
            "SELECT tenant_id, role FROM app_membership WHERE user_id = ? AND tenant_id IN (";

    private static final String COUNT_USERS = "SELECT COUNT(*) FROM app_user";

    /**
     * A rotation is also the answer to "somebody else chose this secret": the requirement is lifted by the same
     * statement that stores the new hash, because a flag that had to be cleared by a second call would be a
     * flag some path would forget to clear.
     */
    private static final String UPDATE_PASSWORD =
            "UPDATE app_user SET password_hash = ?, password_change_required = 0 WHERE id = ?";

    /**
     * The mirror of the statement above: a secret somebody else typed is not an answered question, so the same
     * write that stores it also asks it again. One statement, because a reset that cleared the hash and forgot
     * the flag would leave an account using an administrator's password with nothing left to tell it not to.
     */
    private static final String UPDATE_PASSWORD_REQUIRING_ROTATION =
            "UPDATE app_user SET password_hash = ?, password_change_required = 1 WHERE id = ?";

    /**
     * The suspension, with the invariant inside the write. Read the javadoc on the port method for why no
     * ordering of separate reads can do this job; what is decided here is only how to say it in one statement
     * that both engines accept.
     *
     * <p>The nesting is load-bearing, not style. MySQL rejects a subquery that names the table being updated
     * (error 1093) while SQLite allows it, and the way out that both accept is to make every reference to
     * {@code app_user} below this line live inside a derived table, which the optimiser materialises as its own
     * relation. {@code SnapshotOrderProbeTest} established that shape against a real server: it is accepted,
     * and two racing suspensions of one shared tenant's owners end up with exactly one writer through — the
     * loser either finds the condition false, or is deadlocked (1213) and retried by
     * {@code RetryingUnitOfWork} into the same answer.
     *
     * <p>So: for every tenant where the target holds OWNER, if no <em>other</em> active owner remains there,
     * the {@code WHERE} is false and zero rows are written.
     */
    private static final String SUSPEND_UNLESS_LAST_ACTIVE_OWNER =
            "UPDATE app_user SET status = 'DISABLED' WHERE id = ?"
                    + " AND NOT EXISTS (SELECT 1 FROM ("
                    + "SELECT stranded_tenant FROM ("
                    + "SELECT mine.tenant_id AS stranded_tenant FROM app_membership mine"
                    + " WHERE mine.user_id = ? AND mine.role = 'OWNER'"
                    + " AND NOT EXISTS (SELECT 1 FROM app_membership holder"
                    + " JOIN app_user account ON account.id = holder.user_id"
                    + " WHERE holder.tenant_id = mine.tenant_id AND holder.role = 'OWNER'"
                    + " AND account.status = 'ACTIVE' AND holder.user_id <> ?)"
                    + ") without_a_successor"
                    + ") AS strand_check WHERE strand_check.stranded_tenant IS NOT NULL)";

    /**
     * Reinstating has no condition to enforce, so it says nothing about owners: an unconditional write is the
     * honest statement, and the difference between this and the one above is the difference between the two
     * directions of the same permission.
     */
    private static final String REINSTATE = "UPDATE app_user SET status = 'ACTIVE' WHERE id = ?";

    /**
     * The batch half of "which of these people are members": the same rows {@link #rolesOf} reads, one tenant
     * and a set of people at a time. {@code DISTINCT} folds the one row per role into the one fact being asked
     * about, and the tenant condition is the scope exactly as it is in the single read.
     */
    private static final String SELECT_MEMBERS_AMONG =
            "SELECT DISTINCT user_id FROM app_membership WHERE tenant_id = ? AND user_id IN (?users?)";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final FullRoleInvariant fullRoles;

    public JdbcUserStore(JdbcTemplate jdbc) {
        this(jdbc, new DataSourceTransactionManager(jdbc.getDataSource()));
    }

    public JdbcUserStore(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactionManager);
        this.fullRoles = new FullRoleInvariant(jdbc);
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
        return jdbc.query(SELECT_USER + "login_name = ?", MAPPER, loginName).stream()
                .findFirst();
    }

    @Override
    public Optional<UserAccount> findById(UUID id) {
        return jdbc.query(SELECT_USER + "id = ?", MAPPER, id.toString()).stream()
                .findFirst();
    }

    @Override
    public Set<Role> rolesOf(UUID userId, TenantId tenant) {
        Set<Role> roles = new HashSet<>(jdbc.query(
                SELECT_ROLES,
                (ResultSet rs, int _) -> Role.valueOf(rs.getString("role")),
                userId.toString(),
                tenant.toString()));
        return Set.copyOf(roles);
    }

    /**
     * The accounts among these ids in one statement. {@code SELECT_USER} already carries every account column,
     * so the batch read is its predicate widened rather than a second copy of the projection - the two reads
     * cannot drift on what an account row holds.
     *
     * <p>An id whose row is gone is absent from the answer rather than an error: accounts are global, and a
     * caller naming an id it read from the chain is asking a question the chain may outlive.
     */
    @Override
    public Map<UUID, UserAccount> findByIds(List<UUID> ids) {
        Objects.requireNonNull(ids, "ids");
        if (ids.isEmpty()) {
            return Map.of();
        }
        List<String> args = ids.stream().map(UUID::toString).toList();
        List<UserAccount> accounts =
                jdbc.query(SELECT_USER + "id IN (" + placeholders(ids.size()) + ")", MAPPER, args.toArray());
        Map<UUID, UserAccount> found = new LinkedHashMap<>();
        for (UserAccount account : accounts) {
            found.put(account.id(), account);
        }
        return Map.copyOf(found);
    }

    /**
     * Which of these people hold a role in one tenant, in one statement. The rows are the ones {@link #rolesOf}
     * reads, narrowed to the named people and folded to the ids that matched - the answer is a membership
     * question, so it does not need to carry the role sets themselves.
     */
    @Override
    public Set<UUID> membersAmong(TenantId tenant, List<UUID> userIds) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(userIds, "userIds");
        if (userIds.isEmpty()) {
            return Set.of();
        }
        List<Object> args = new ArrayList<>(userIds.size() + 1);
        args.add(tenant.toString());
        for (UUID userId : userIds) {
            args.add(userId.toString());
        }
        Set<UUID> members = new LinkedHashSet<>();
        jdbc.query(
                SELECT_MEMBERS_AMONG.replace("?users?", placeholders(userIds.size())),
                (ResultSet rs, int _) -> {
                    members.add(UUID.fromString(rs.getString("user_id")));
                    return null;
                },
                args.toArray());
        return Set.copyOf(members);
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

    /** Fills a {@code ?name?} placeholder with one bind marker per id the caller named. */
    private static String placeholders(int count) {
        return String.join(", ", Collections.nCopies(count, "?"));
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

    /**
     * One join, because "who is in this tenant" is a question about membership rows and the answer has to
     * carry the person's name: asking for ids and then reading each account separately would be N+1 queries
     * for a list a human watches while it loads.
     *
     * <p>Rows come back per (member, role) in login-name order and are folded here, so the order of the
     * folded list is the order of the first row of each member — the ordering rule the port promises is a
     * property of the SQL, not of a map that happens to iterate in insertion order by luck.
     */
    @Override
    public List<UserStore.TenantMember> membersIn(TenantId tenant) {
        return queryMembers(SELECT_TENANT_MEMBERS, tenant.toString());
    }

    @Override
    public PageResult<UserStore.TenantMember> pageMembersIn(
            TenantId tenant, ResolvedScope scope, String callerId, PageRequest request) {
        // The roster has one row per (member, role), so the page cuts on distinct members and the roles of
        // that page are read afterwards; a raw LIMIT would split one person's roles across two pages.
        ScopeSql scoped = ScopeSql.of(scope, callerId, "m.user_id", "m.user_id");
        List<Object> args = new ArrayList<>();
        args.add(tenant.toString());
        args.addAll(scoped.args());

        Integer total =
                jdbc.queryForObject(COUNT_TENANT_MEMBERS + " AND " + scoped.sql(), Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(request.size());
        pageArgs.add(request.offset());
        List<String> ids = jdbc.query(
                SELECT_TENANT_MEMBER_IDS + " AND " + scoped.sql()
                        + " GROUP BY m.user_id ORDER BY MIN(u.login_name) LIMIT ? OFFSET ?",
                (rs, _) -> rs.getString(1),
                pageArgs.toArray());
        if (ids.isEmpty()) {
            return PageResult.of(List.of(), total == null ? 0 : total, request);
        }
        String in = String.join(", ", Collections.nCopies(ids.size(), "?"));
        List<Object> memberArgs = new ArrayList<>();
        memberArgs.add(tenant.toString());
        memberArgs.addAll(ids);
        return PageResult.of(
                queryMembers(
                        SELECT_TENANT_MEMBERS_BASE + " AND m.user_id IN (" + in + ")"
                                + " ORDER BY u.login_name, m.role",
                        memberArgs.toArray()),
                total == null ? 0 : total,
                request);
    }

    private List<UserStore.TenantMember> queryMembers(String sql, Object... args) {
        Map<String, List<Object[]>> byMember = new LinkedHashMap<>();
        jdbc.query(
                sql,
                (ResultSet rs, int _) -> {
                    String id = rs.getString("user_id");
                    byMember.computeIfAbsent(id, key -> new ArrayList<>()).add(new Object[] {
                        rs.getString("login_name"),
                        rs.getString("display_name"),
                        rs.getString("status"),
                        rs.getBoolean("password_change_required"),
                        rs.getBoolean("mfa_enrolled"),
                        rs.getString("role")
                    });
                    return null;
                },
                args);

        List<UserStore.TenantMember> members = new ArrayList<>();
        for (Map.Entry<String, List<Object[]>> member : byMember.entrySet()) {
            Set<Role> roles = new HashSet<>();
            for (Object[] row : member.getValue()) {
                roles.add(Role.valueOf((String) row[5]));
            }
            Object[] first = member.getValue().getFirst();
            members.add(new UserStore.TenantMember(
                    UUID.fromString(member.getKey()),
                    (String) first[0],
                    (String) first[1],
                    roles,
                    UserAccount.Status.valueOf((String) first[2]),
                    (Boolean) first[3],
                    (Boolean) first[4]));
        }
        return List.copyOf(members);
    }

    @Override
    public List<Membership> membershipsOf(UUID userId) {
        // Grouped here rather than with one query per tenant: the table already holds one row per role, and
        // asking it "which tenants, with which roles" in N+1 round trips would make the list a function of
        // how many tenants a person has accumulated.
        Map<TenantId, Set<Role>> byTenant = new LinkedHashMap<>();
        jdbc.query(
                SELECT_MEMBERSHIPS,
                (ResultSet rs, int _) -> {
                    TenantId tenant = new TenantId(UUID.fromString(rs.getString("tenant_id")));
                    byTenant.computeIfAbsent(tenant, _ -> new LinkedHashSet<>())
                            .add(Role.valueOf(rs.getString("role")));
                    return null;
                },
                userId.toString());

        return byTenant.entrySet().stream()
                .map(entry -> new Membership(entry.getKey(), entry.getValue()))
                .toList();
    }

    @Override
    public PageResult<Membership> pageMembershipsOf(UUID userId, PageRequest request, String query) {
        String q = query == null ? "" : query.trim();
        boolean filtered = !q.isEmpty();
        Object[] countArgs =
                filtered ? new Object[] {userId.toString(), likeFragment(q)} : new Object[] {userId.toString()};
        Integer total = jdbc.queryForObject(
                filtered ? COUNT_MEMBERSHIPS_OF_BY_NAME : COUNT_MEMBERSHIPS_OF, Integer.class, countArgs);
        List<String> tenantIds = jdbc.query(
                filtered ? SELECT_MEMBERSHIP_TENANTS_BY_NAME : SELECT_MEMBERSHIP_TENANTS,
                (rs, _) -> rs.getString(1),
                filtered
                        ? new Object[] {userId.toString(), likeFragment(q), request.size(), request.offset()}
                        : new Object[] {userId.toString(), request.size(), request.offset()});
        if (tenantIds.isEmpty()) {
            return PageResult.of(List.of(), total == null ? 0 : total, request);
        }
        String in = String.join(", ", Collections.nCopies(tenantIds.size(), "?"));
        List<Object> args = new ArrayList<>();
        args.add(userId.toString());
        args.addAll(tenantIds);
        Map<TenantId, Set<Role>> byTenant = new LinkedHashMap<>();
        jdbc.query(
                SELECT_MEMBERSHIP_ROLES + in + ") ORDER BY tenant_id, role",
                (ResultSet rs, int _) -> {
                    TenantId tenant = new TenantId(UUID.fromString(rs.getString("tenant_id")));
                    byTenant.computeIfAbsent(tenant, _ -> new LinkedHashSet<>())
                            .add(Role.valueOf(rs.getString("role")));
                    return null;
                },
                args.toArray());
        List<Membership> page = new ArrayList<>(tenantIds.size());
        for (String tenantId : tenantIds) {
            TenantId tenant = new TenantId(UUID.fromString(tenantId));
            page.add(new Membership(tenant, byTenant.getOrDefault(tenant, Set.of())));
        }
        return PageResult.of(page, total == null ? 0 : total, request);
    }

    /** Escapes LIKE wildcards so a search for the literal text "%off" is a name match, not a wildcard; the
     *  ESCAPE clause in both statements names the backslash. */
    private static String likeFragment(String raw) {
        String escaped = raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        return "%" + escaped + "%";
    }

    @Override
    public boolean hasAnyUser() {
        Integer counted = jdbc.queryForObject(COUNT_USERS, Integer.class);
        return counted != null && counted > 0;
    }

    private static final String BUMP_PERMISSION_VERSION =
            "UPDATE tenant_member_rbac SET version = version + 1 WHERE tenant_id = ? AND user_id = ?";

    @Override
    public void bumpPermissionVersion(TenantId tenant, UUID userId) {
        jdbc.update(BUMP_PERMISSION_VERSION, tenant.toString(), userId.toString());
    }

    private static final RowMapper<UserAccount> MAPPER = (rs, _) -> {
        return new UserAccount(
                UUID.fromString(rs.getString("id")),
                rs.getString("login_name"),
                rs.getString("display_name"),
                rs.getString("password_hash"),
                UserAccount.Origin.valueOf(rs.getString("identity_source")),
                UserAccount.Status.valueOf(rs.getString("status")),
                rs.getBoolean("password_change_required"),
                Instant.ofEpochMilli(rs.getLong("created_at_epoch_millis")));
    };
}

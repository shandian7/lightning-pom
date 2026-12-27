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
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.Role;
import com.lightningpom.platform.infra.jdbc.ScopeSql;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * The reads of {@link JdbcUserStore}: account lookups, role reads, the tenant roster and the person's own
 * membership pages.
 *
 * <p>Extracted so the store keeps its write path and its registered statement aliases; every statement still runs
 * through the same {@link JdbcTemplate} and returns the same shapes, with the ordering rules the port promises
 * living in the SQL rather than in a map that iterates in insertion order by luck.
 */
final class UserDirectoryQueries {

    private static final RowMapper<UserAccount> MAPPER = (rs, _) -> new UserAccount(
            UUID.fromString(rs.getString("id")),
            rs.getString("login_name"),
            rs.getString("display_name"),
            rs.getString("password_hash"),
            UserAccount.Origin.valueOf(rs.getString("identity_source")),
            UserAccount.Status.valueOf(rs.getString("status")),
            rs.getBoolean("password_change_required"),
            Instant.ofEpochMilli(rs.getLong("created_at_epoch_millis")));

    private final JdbcTemplate jdbc;

    UserDirectoryQueries(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    Optional<UserAccount> findByLogin(String loginName) {
        return jdbc.query(IdentitySql.SELECT_USER + "login_name = ?", MAPPER, loginName).stream()
                .findFirst();
    }

    Optional<UserAccount> findById(UUID id) {
        return jdbc.query(IdentitySql.SELECT_USER + "id = ?", MAPPER, id.toString()).stream()
                .findFirst();
    }

    Set<Role> rolesOf(UUID userId, TenantId tenant) {
        Set<Role> roles = new HashSet<>(jdbc.query(
                IdentitySql.SELECT_ROLES,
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
    Map<UUID, UserAccount> findByIds(List<UUID> ids) {
        Objects.requireNonNull(ids, "ids");
        if (ids.isEmpty()) {
            return Map.of();
        }
        List<String> args = ids.stream().map(UUID::toString).toList();
        List<UserAccount> accounts = jdbc.query(
                IdentitySql.SELECT_USER + "id IN (" + placeholders(ids.size()) + ")", MAPPER, args.toArray());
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
    Set<UUID> membersAmong(TenantId tenant, List<UUID> userIds) {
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
                IdentitySql.SELECT_MEMBERS_AMONG.replace("?users?", placeholders(userIds.size())),
                (ResultSet rs, int _) -> {
                    members.add(UUID.fromString(rs.getString("user_id")));
                    return null;
                },
                args.toArray());
        return Set.copyOf(members);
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
    List<UserStore.TenantMember> membersIn(TenantId tenant) {
        return queryMembers(IdentitySql.SELECT_TENANT_MEMBERS, tenant.toString());
    }

    PageResult<UserStore.TenantMember> pageMembersIn(
            TenantId tenant, ResolvedScope scope, String callerId, PageRequest request) {
        // The roster has one row per (member, role), so the page cuts on distinct members and the roles of
        // that page are read afterwards; a raw LIMIT would split one person's roles across two pages.
        ScopeSql scoped = ScopeSql.of(scope, callerId, "m.user_id", "m.user_id");
        List<Object> args = new ArrayList<>();
        args.add(tenant.toString());
        args.addAll(scoped.args());

        Integer total = jdbc.queryForObject(
                IdentitySql.COUNT_TENANT_MEMBERS + " AND " + scoped.sql(), Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(request.size());
        pageArgs.add(request.offset());
        List<String> ids = jdbc.query(
                IdentitySql.SELECT_TENANT_MEMBER_IDS + " AND " + scoped.sql()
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
                        IdentitySql.SELECT_TENANT_MEMBERS_BASE + " AND m.user_id IN (" + in + ")"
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

    List<UserStore.Membership> membershipsOf(UUID userId) {
        // Grouped here rather than with one query per tenant: the table already holds one row per role, and
        // asking it "which tenants, with which roles" in N+1 round trips would make the list a function of
        // how many tenants a person has accumulated.
        Map<TenantId, Set<Role>> byTenant = new LinkedHashMap<>();
        jdbc.query(
                IdentitySql.SELECT_MEMBERSHIPS,
                (ResultSet rs, int _) -> {
                    TenantId tenant = new TenantId(UUID.fromString(rs.getString("tenant_id")));
                    byTenant.computeIfAbsent(tenant, _ -> new LinkedHashSet<>())
                            .add(Role.valueOf(rs.getString("role")));
                    return null;
                },
                userId.toString());

        return byTenant.entrySet().stream()
                .map(entry -> new UserStore.Membership(entry.getKey(), entry.getValue()))
                .toList();
    }

    PageResult<UserStore.Membership> pageMembershipsOf(UUID userId, PageRequest request, String query) {
        String q = query == null ? "" : query.trim();
        boolean filtered = !q.isEmpty();
        Object[] countArgs =
                filtered ? new Object[] {userId.toString(), likeFragment(q)} : new Object[] {userId.toString()};
        Integer total = jdbc.queryForObject(
                filtered ? IdentitySql.COUNT_MEMBERSHIPS_OF_BY_NAME : IdentitySql.COUNT_MEMBERSHIPS_OF,
                Integer.class,
                countArgs);
        List<String> tenantIds = jdbc.query(
                filtered ? IdentitySql.SELECT_MEMBERSHIP_TENANTS_BY_NAME : IdentitySql.SELECT_MEMBERSHIP_TENANTS,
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
                IdentitySql.SELECT_MEMBERSHIP_ROLES + in + ") ORDER BY tenant_id, role",
                (ResultSet rs, int _) -> {
                    TenantId tenant = new TenantId(UUID.fromString(rs.getString("tenant_id")));
                    byTenant.computeIfAbsent(tenant, _ -> new LinkedHashSet<>())
                            .add(Role.valueOf(rs.getString("role")));
                    return null;
                },
                args.toArray());
        List<UserStore.Membership> page = new ArrayList<>(tenantIds.size());
        for (String tenantId : tenantIds) {
            TenantId tenant = new TenantId(UUID.fromString(tenantId));
            page.add(new UserStore.Membership(tenant, byTenant.getOrDefault(tenant, Set.of())));
        }
        return PageResult.of(page, total == null ? 0 : total, request);
    }

    /** Escapes LIKE wildcards so a search for the literal text "%off" is a name match, not a wildcard; the
     *  ESCAPE clause in both statements names the backslash. */
    private static String likeFragment(String raw) {
        String escaped = raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        return "%" + escaped + "%";
    }

    /** Fills a {@code ?name?} placeholder with one bind marker per id the caller named. */
    private static String placeholders(int count) {
        return String.join(", ", Collections.nCopies(count, "?"));
    }
}

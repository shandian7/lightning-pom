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

/**
 * The identity store's statements, in one place.
 *
 * <p>Extracted from {@link JdbcUserStore}, which keeps a same-named alias for every constant: the tenant-scope
 * inventory reflects over the adapter's static String fields keyed as {@code JdbcUserStore.<name>}, so moving the
 * text cannot move the names. Keeping the class name off the {@code Jdbc*} prefix is deliberate - the inventory
 * walks compiled {@code Jdbc*} classes, and these statements are accounted where they were registered.
 */
final class IdentitySql {

    static final String USER_COLUMNS =
            "id, login_name, display_name, password_hash, identity_source, status, password_change_required, "
                    + "created_at_epoch_millis";

    static final String INSERT_USER = "INSERT INTO app_user (" + USER_COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?)";

    static final String INSERT_MEMBERSHIP =
            "INSERT INTO app_membership (user_id, tenant_id, role, created_at_epoch_millis) VALUES (?, ?, ?, ?)";

    static final String SELECT_USER = "SELECT " + USER_COLUMNS + " FROM app_user WHERE ";

    static final String SELECT_ROLES = "SELECT role FROM app_membership WHERE user_id = ? AND tenant_id = ?";

    static final String DELETE_MEMBERSHIP =
            "DELETE FROM app_membership WHERE user_id = ? AND tenant_id = ? AND role IN (?roles?)";

    static final String INSERT_MEMBER_ROLE_FROM_LEGACY =
            "INSERT INTO member_role (tenant_id, user_id, role_id, created_at_epoch_millis)"
                    + " SELECT ?, ?, r.id, ? FROM tenant_role r"
                    + " WHERE r.tenant_id = ? AND r.slug = LOWER(?)"
                    + " AND NOT EXISTS (SELECT 1 FROM member_role m WHERE m.tenant_id = ?"
                    + " AND m.user_id = ? AND m.role_id = r.id)";

    static final String DELETE_MEMBER_ROLES = "DELETE FROM member_role WHERE tenant_id = ? AND user_id = ?";

    static final String DELETE_MEMBER_ROLES_BY_LEGACY = "DELETE FROM member_role WHERE tenant_id = ? AND user_id = ?"
            + " AND role_id IN (SELECT id FROM tenant_role WHERE tenant_id = ? AND slug IN (?roles?))";

    static final String MARK_MEMBER = "INSERT INTO tenant_member_rbac (tenant_id, user_id, marked_at_epoch_millis)"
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
    static final String DELETE_MEMBERSHIP_WITH_OWNER_GUARD = DELETE_MEMBERSHIP
            + " AND NOT EXISTS (SELECT 1 FROM ("
            + "SELECT mine.tenant_id AS stranded_tenant FROM app_membership mine"
            + " WHERE mine.user_id = ? AND mine.role = 'OWNER' AND mine.tenant_id = ?"
            + " AND NOT EXISTS (SELECT 1 FROM app_membership holder"
            + " JOIN app_user account ON account.id = holder.user_id"
            + " WHERE holder.tenant_id = mine.tenant_id AND holder.role = 'OWNER'"
            + " AND account.status = 'ACTIVE' AND holder.user_id <> ?)"
            + ") AS strand_check WHERE strand_check.stranded_tenant IS NOT NULL)";

    static final String SELECT_MEMBERSHIPS =
            "SELECT tenant_id, role FROM app_membership WHERE user_id = ? ORDER BY tenant_id, role";

    static final String SELECT_TENANT_MEMBERS_BASE =
            "SELECT m.user_id, u.login_name, u.display_name, u.status, u.password_change_required,"
                    + " (f.confirmed_at_epoch_millis IS NOT NULL) AS mfa_enrolled, m.role"
                    + " FROM app_membership m"
                    + " JOIN app_user u ON u.id = m.user_id"
                    + " LEFT JOIN app_user_mfa f ON f.user_id = u.id"
                    + " WHERE m.tenant_id = ?";

    static final String SELECT_TENANT_MEMBERS = SELECT_TENANT_MEMBERS_BASE + " ORDER BY u.login_name, m.role";

    static final String TENANT_MEMBER_FROM =
            " FROM app_membership m JOIN app_user u ON u.id = m.user_id WHERE m.tenant_id = ?";

    static final String COUNT_TENANT_MEMBERS = "SELECT COUNT(DISTINCT m.user_id)" + TENANT_MEMBER_FROM;

    static final String SELECT_TENANT_MEMBER_IDS = "SELECT m.user_id" + TENANT_MEMBER_FROM;

    static final String COUNT_MEMBERSHIPS_OF = "SELECT COUNT(DISTINCT tenant_id) FROM app_membership WHERE user_id = ?";

    /** The same count/page with a name filter: the roster is membership rows, the name lives on the tenant,
     *  so the filter exists in the platform_tenant row instead of shipping the whole roster. */
    static final String COUNT_MEMBERSHIPS_OF_BY_NAME = "SELECT COUNT(DISTINCT m.tenant_id) FROM app_membership m"
            + " WHERE m.user_id = ? AND EXISTS (SELECT 1 FROM tenant t"
            + " WHERE t.id = m.tenant_id AND LOWER(t.display_name) LIKE LOWER(?) ESCAPE '\\')";

    static final String COUNT_MEMBERSHIPS_IN_TENANT =
            "SELECT COUNT(*) FROM app_membership WHERE user_id = ? AND tenant_id = ?";

    static final String SELECT_MEMBERSHIP_TENANT_IDS =
            "SELECT DISTINCT tenant_id FROM app_membership WHERE user_id = ?";

    static final String SELECT_MEMBERSHIP_TENANTS =
            "SELECT DISTINCT tenant_id FROM app_membership WHERE user_id = ? ORDER BY tenant_id LIMIT ? OFFSET ?";

    static final String SELECT_MEMBERSHIP_TENANTS_BY_NAME = "SELECT DISTINCT m.tenant_id FROM app_membership m"
            + " WHERE m.user_id = ? AND EXISTS (SELECT 1 FROM tenant t"
            + " WHERE t.id = m.tenant_id AND LOWER(t.display_name) LIKE LOWER(?) ESCAPE '\\')"
            + " ORDER BY (SELECT t2.display_name FROM tenant t2 WHERE t2.id = m.tenant_id)"
            + " LIMIT ? OFFSET ?";

    static final String SELECT_MEMBERSHIP_ROLES =
            "SELECT tenant_id, role FROM app_membership WHERE user_id = ? AND tenant_id IN (";

    static final String COUNT_USERS = "SELECT COUNT(*) FROM app_user";

    /**
     * A rotation is also the answer to "somebody else chose this secret": the requirement is lifted by the same
     * statement that stores the new hash, because a flag that had to be cleared by a second call would be a
     * flag some path would forget to clear.
     */
    static final String UPDATE_PASSWORD =
            "UPDATE app_user SET password_hash = ?, password_change_required = 0 WHERE id = ?";

    /**
     * The mirror of the statement above: a secret somebody else typed is not an answered question, so the same
     * write that stores it also asks it again. One statement, because a reset that cleared the hash and forgot
     * the flag would leave an account using an administrator's password with nothing left to tell it not to.
     */
    static final String UPDATE_PASSWORD_REQUIRING_ROTATION =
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
    static final String SUSPEND_UNLESS_LAST_ACTIVE_OWNER = "UPDATE app_user SET status = 'DISABLED' WHERE id = ?"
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
    static final String REINSTATE = "UPDATE app_user SET status = 'ACTIVE' WHERE id = ?";

    /**
     * The batch half of "which of these people are members": the same rows {@code rolesOf} reads, one tenant
     * and a set of people at a time. {@code DISTINCT} folds the one row per role into the one fact being asked
     * about, and the tenant condition is the scope exactly as it is in the single read.
     */
    static final String SELECT_MEMBERS_AMONG =
            "SELECT DISTINCT user_id FROM app_membership WHERE tenant_id = ? AND user_id IN (?users?)";

    static final String BUMP_PERMISSION_VERSION =
            "UPDATE tenant_member_rbac SET version = version + 1 WHERE tenant_id = ? AND user_id = ?";

    private IdentitySql() {}
}

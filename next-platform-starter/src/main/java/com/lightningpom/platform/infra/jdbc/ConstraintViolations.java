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
package com.lightningpom.platform.infra.jdbc;

import java.sql.SQLException;
import java.util.Locale;

/**
 * Recognises integrity-constraint violations across the two supported databases.
 *
 * <p>Spring's {@code DuplicateKeyException} cannot be relied on here: the SQLite driver reports a
 * unique violation with a null SQLState and error code 19, so Spring hands back an
 * {@code UncategorizedSQLException} instead. MySQL uses SQLState 23000 and code 1062, and Postgres
 * would use 23505. Catching only Spring's duplicate-key type therefore works on one database and
 * silently fails on the other, which is exactly the kind of difference that should not be discovered
 * in production.
 */
public final class ConstraintViolations {

    private ConstraintViolations() {}

    public static boolean isUniqueViolation(Throwable failure) {
        SQLException sql = rootSqlException(failure);
        if (sql == null) {
            return false;
        }
        int code = sql.getErrorCode();
        if (code == 1062 || "23505".equals(sql.getSQLState())) {
            return true;
        }
        // SQLite uses code 19 for UNIQUE, CHECK, NOT NULL and foreign-key refusals. The sentence is the
        // only part that separates a duplicate row from the other integrity failures.
        return code == 19 && messageOf(sql).toLowerCase(Locale.ROOT).contains("unique constraint failed");
    }

    /** True only when the unique violation names every supplied table/column/index fragment. */
    public static boolean isUniqueViolationOn(Throwable failure, String... fragments) {
        if (!isUniqueViolation(failure)) {
            return false;
        }
        SQLException sql = rootSqlException(failure);
        String message = sql == null ? "" : messageOf(sql).toLowerCase(Locale.ROOT);
        for (String fragment : fragments) {
            if (!message.contains(fragment.toLowerCase(Locale.ROOT))) {
                return false;
            }
        }
        return true;
    }

    public static boolean isUniqueViolationOnRoleSlug(Throwable failure) {
        return isUniqueViolationOn(failure, "tenant_role", "slug")
                || isUniqueViolationOn(failure, "uq_tenant_role_slug");
    }

    public static boolean isUniqueViolationOnPlatformAdminUser(Throwable failure) {
        return isUniqueViolationOn(failure, "platform_admin", "user_id")
                || isUniqueViolationOn(failure, "platform_admin", "primary");
    }

    public static boolean isUniqueViolationOnTenantId(Throwable failure) {
        return isUniqueViolationOn(failure, "tenant.id") || isUniqueViolationOn(failure, "tenant.primary");
    }

    public static boolean isUniqueViolationOnTenantDisplayName(Throwable failure) {
        return isUniqueViolationOn(failure, "tenant", "display_name")
                || isUniqueViolationOn(failure, "uq_tenant_display_name");
    }

    public static boolean isUniqueViolationOnLoginName(Throwable failure) {
        return isUniqueViolationOn(failure, "app_user", "login_name")
                || isUniqueViolationOn(failure, "uq_app_user_login");
    }

    /**
     * True when the violated constraint is the per-tenant agent name.
     *
     * <p>Matched on the column word rather than on an index name, because the two dialects report the
     * same clash differently: SQLite names the columns ({@code agent.tenant_id, agent.name}) and MySQL
     * names the index ({@code agent.uq_agent_name}). Any other unique violation is deliberately left
     * alone, so an unexpected constraint surfaces as itself instead of being mislabelled as a name
     * clash.
     */
    public static boolean isUniqueViolationOnName(Throwable failure) {
        if (!isUniqueViolation(failure)) {
            return false;
        }
        SQLException sql = rootSqlException(failure);
        return sql != null && messageOf(sql).toLowerCase(Locale.ROOT).contains("name");
    }

    /**
     * The same idea as {@link #isUniqueViolationOnName}, for the other unique column on that table: a machine
     * that re-enrolls with a fresh code but the same key pair hits {@code uq_agent_public_key}, and identity is
     * the public key — two rows for one key would make "who is connecting" ambiguous again.
     */
    public static boolean isUniqueViolationOnPublicKey(Throwable failure) {
        if (!isUniqueViolation(failure)) {
            return false;
        }
        SQLException sql = rootSqlException(failure);
        return sql != null && messageOf(sql).toLowerCase(Locale.ROOT).contains("public_key");
    }

    /**
     * The metric sample's one-row-per-instant rule (V89): true when a duplicate 30-second sample was refused.
     * SQLite names the column ({@code sampled_at_epoch_millis}), MySQL names the index
     * ({@code uq_agent_metric_sample_time}); either word identifies the same rule.
     */
    public static boolean isUniqueViolationOnMetricSampleTime(Throwable failure) {
        if (!isUniqueViolation(failure)) {
            return false;
        }
        SQLException sql = rootSqlException(failure);
        String message = sql == null ? "" : messageOf(sql).toLowerCase(Locale.ROOT);
        return message.contains("sampled_at") || message.contains("sample_time");
    }

    /**
     * The registry table's unique column: one row per host per tenant. Matched on the word the two dialects
     * both use - SQLite names the columns, MySQL names {@code uq_docker_registry_host}.
     */
    public static boolean isUniqueViolationOnHost(Throwable failure) {
        if (!isUniqueViolation(failure)) {
            return false;
        }
        SQLException sql = rootSqlException(failure);
        return sql != null && messageOf(sql).toLowerCase(Locale.ROOT).contains("host");
    }

    /**
     * The repository table's unique column: one row per url per tenant. Matched on the word the two dialects
     * both use - SQLite names the columns, MySQL names {@code uq_git_repository_url}.
     */
    public static boolean isUniqueViolationOnUrl(Throwable failure) {
        if (!isUniqueViolation(failure)) {
            return false;
        }
        SQLException sql = rootSqlException(failure);
        return sql != null && messageOf(sql).toLowerCase(Locale.ROOT).contains("url");
    }

    /**
     * The repository reference a build configuration names, held by the engine since V50: true when a write
     * was refused because the configuration names no repository row, or because a repository a configuration
     * still names was being deleted.
     *
     * <p>Matched on the words the two dialects both use, for the same reason {@link #isUniqueViolationOnName}
     * matches on a word: MySQL reports "a foreign key constraint fails ... CONSTRAINT
     * {@code fk_build_config_repository}" with code 1451 (parent refused) or 1452 (child refused); the SQLite
     * triggers raise the sentence themselves on every connection - the declared key only answers a connection
     * that enabled the pragma, and its sentence carries the words too. NOT NULL and CHECK violations also
     * arrive as SQLite code 19, so the words - not the code - are what separates an orphaned repository
     * reference from every other refusal on these two tables.
     */
    public static boolean isForeignKeyViolationOnRepository(Throwable failure) {
        SQLException sql = rootSqlException(failure);
        if (sql == null) {
            return false;
        }
        String message = messageOf(sql).toLowerCase(Locale.ROOT);
        return message.contains("foreign key") && message.contains("repository");
    }

    /**
     * The run rows' reference to their configuration (V51): true when a configuration delete was refused
     * because runs still name it. Matched on the words both dialects carry - MySQL's constraint name
     * {@code fk_build_run_config} and SQLite's trigger sentence both contain {@code build_run}.
     */
    public static boolean isBuildRunReferenceViolation(Throwable failure) {
        SQLException sql = rootSqlException(failure);
        if (sql == null) {
            return false;
        }
        String message = messageOf(sql).toLowerCase(Locale.ROOT);
        return message.contains("foreign key") && message.contains("build_run");
    }

    /**
     * The release table's one-running-per-run claim (V57): true when a second row tried to hold the same
     * {@code (tenant_id, running_run_id)}. The word test is not decoration - SQLite reports every constraint
     * (unique, foreign key, CHECK) with its code 19, so {@link #isUniqueViolation} alone would read the run
     * reference's trigger as "somebody else already claimed this run".
     */
    public static boolean isBuildReleaseRunningViolation(Throwable failure) {
        if (!isUniqueViolation(failure)) {
            return false;
        }
        SQLException sql = rootSqlException(failure);
        return sql != null && messageOf(sql).toLowerCase(Locale.ROOT).contains("running");
    }

    /**
     * The captured file table's one-path-per-target rule (V88): true when a second row tried to hold the
     * same (tenant_id, batch_id, target_id, relative_path).
     *
     * <p>Matched on the word both dialects carry for that rule - SQLite names the column
     * ({@code build_release_file.relative_path}) and MySQL names the index
     * ({@code uq_build_release_file_path}) - so a repeated id is not mistaken for a repeated path, and the
     * foreign key refusals the SQLite triggers raise (which also arrive with code 19) are not either.
     */
    public static boolean isBuildReleaseFilePathViolation(Throwable failure) {
        if (!isUniqueViolation(failure)) {
            return false;
        }
        SQLException sql = rootSqlException(failure);
        return sql != null && messageOf(sql).toLowerCase(Locale.ROOT).contains("path");
    }

    /**
     * The rollback table's one-running-rollback-per-release claim (V88): true when a second row tried to
     * hold the same (tenant_id, running_batch_id).
     *
     * <p>The same word test as {@link #isBuildReleaseRunningViolation}, for the same reason: SQLite reports
     * every constraint with code 19, so the claim cannot be read off the code alone.
     */
    public static boolean isBuildReleaseRollbackRunningViolation(Throwable failure) {
        if (!isUniqueViolation(failure)) {
            return false;
        }
        SQLException sql = rootSqlException(failure);
        return sql != null && messageOf(sql).toLowerCase(Locale.ROOT).contains("running");
    }

    /**
     * True when a failed transaction is worth starting again: either someone else took the sequence
     * this append wanted, or the two transactions deadlocked while trying to. Neither says anything is
     * wrong with the work itself, and both are what a hash chain under concurrent operators looks like.
     *
     * <p>Anything else is a bug or a real constraint, and repeating it turns one error into ten.
     */
    public static boolean isRetryableContention(Throwable failure) {
        if (isUniqueViolation(failure)) {
            return true;
        }
        SQLException sql = rootSqlException(failure);
        if (sql == null) {
            return false;
        }
        String state = sql.getSQLState();
        // 40001 is the SQL standard for deadlock, MySQL reports 40001/40001-with-1213 and lock-wait
        // timeouts as HY000/1205, and SQLite reports SQLITE_BUSY as 5 with a null SQLState.
        return "40001".equals(state)
                || sql.getErrorCode() == 1213
                || sql.getErrorCode() == 1205
                || sql.getErrorCode() == 5;
    }

    private static SQLException rootSqlException(Throwable failure) {
        Throwable current = failure;
        while (current != null) {
            if (current instanceof SQLException sql) {
                return sql;
            }
            current = current.getCause();
        }
        return null;
    }

    private static String messageOf(SQLException sql) {
        String message = sql.getMessage();
        return message == null ? "" : message;
    }
}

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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.UncategorizedSQLException;

class ConstraintViolationsTest {

    @Test
    void sqliteUniqueViolationNeedsTheUniqueSentence() {
        assertTrue(isUnique(sqlite(19, "UNIQUE constraint failed: tenant_role.tenant_id, tenant_role.slug")));
        assertFalse(isUnique(sqlite(19, "CHECK constraint failed: ck_role_scope_kind")));
        assertFalse(isUnique(sqlite(19, "NOT NULL constraint failed: tenant_role.slug")));
        assertFalse(isUnique(sqlite(19, "FOREIGN KEY constraint failed")));
    }

    @Test
    void mysqlDuplicateEntryIsUniqueButOtherIntegrityErrorsAreNot() {
        assertTrue(isUnique(mysql(1062, "23000", "Duplicate entry 'x' for key 'tenant.PRIMARY'")));
        assertFalse(isUnique(mysql(1452, "23000", "Cannot add or update a child row")));
        assertFalse(isUnique(mysql(1048, "23000", "Column cannot be null")));
    }

    @Test
    void specificUniqueConstraintsDoNotSwallowAnotherColumnsConflict() {
        assertTrue(ConstraintViolations.isUniqueViolationOnRoleSlug(
                sqlite(19, "UNIQUE constraint failed: tenant_role.tenant_id, tenant_role.slug")));
        assertFalse(ConstraintViolations.isUniqueViolationOnRoleSlug(
                sqlite(19, "UNIQUE constraint failed: tenant_role.id")));
        assertTrue(ConstraintViolations.isUniqueViolationOnPlatformAdminUser(
                mysql(1062, "23000", "Duplicate entry 'u' for key 'platform_admin.PRIMARY'")));
        assertTrue(ConstraintViolations.isUniqueViolationOnTenantId(sqlite(19, "UNIQUE constraint failed: tenant.id")));
        assertTrue(ConstraintViolations.isUniqueViolationOnTenantDisplayName(
                sqlite(19, "UNIQUE constraint failed: tenant.display_name")));
        assertFalse(ConstraintViolations.isUniqueViolationOnTenantDisplayName(
                sqlite(19, "UNIQUE constraint failed: tenant.id")));
        assertTrue(ConstraintViolations.isUniqueViolationOnLoginName(
                mysql(1062, "23000", "Duplicate entry 'u' for key 'app_user.uq_app_user_login'")));
    }

    private static boolean isUnique(SQLException sql) {
        return ConstraintViolations.isUniqueViolation(
                new UncategorizedSQLException("write refused", sql.getSQLState(), sql));
    }

    private static SQLException sqlite(int code, String message) {
        return new SQLException(message, null, code);
    }

    private static SQLException mysql(int code, String state, String message) {
        return new SQLException(message, state, code);
    }
}

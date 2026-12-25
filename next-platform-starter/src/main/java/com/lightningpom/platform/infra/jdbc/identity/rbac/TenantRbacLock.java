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
package com.lightningpom.platform.infra.jdbc.identity.rbac;

import com.lightningpom.core.TenantId;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/** The one write lock shared by legacy membership, dynamic roles and account-status changes. */
public final class TenantRbacLock {

    private static final String ENSURE =
            "INSERT INTO tenant_rbac_lock (tenant_id, version) SELECT ?, 0 WHERE NOT EXISTS ("
                    + "SELECT 1 FROM tenant_rbac_lock WHERE tenant_id = ?)";
    private static final String LOCK = "UPDATE tenant_rbac_lock SET version = version + 1 WHERE tenant_id = ?";

    private TenantRbacLock() {}

    public static void lock(JdbcTemplate jdbc, TenantId tenant) {
        String id = tenant.toString();
        try {
            jdbc.update(ENSURE, id, id);
        } catch (DataAccessException raced) {
            boolean expected = ConstraintViolations.isUniqueViolationOn(raced, "tenant_rbac_lock", "tenant_id")
                    || ConstraintViolations.isUniqueViolationOn(raced, "tenant_rbac_lock", "primary");
            if (!expected) {
                throw raced;
            }
        }
        if (jdbc.update(LOCK, id) == 0) {
            throw new IllegalStateException("tenant " + tenant + " has no RBAC lock row");
        }
    }
}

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
package com.lightningpom.platform.infra.jdbc.rbac;

import com.lightningpom.core.security.LastPlatformAdminException;
import com.lightningpom.core.security.PlatformAdminAlreadyExistsException;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.PlatformAdminUserNotFoundException;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** The platform administrator table; no tenant column exists on this list by design. */
public class JdbcPlatformAdminStore implements PlatformAdminStore {

    private static final String EXISTS = "SELECT COUNT(*) FROM platform_admin WHERE user_id = ?";
    private static final String USER_EXISTS = "SELECT COUNT(*) FROM app_user WHERE id = ?";
    private static final String LIST = "SELECT user_id FROM platform_admin ORDER BY user_id";
    private static final String COUNT = "SELECT COUNT(*) FROM platform_admin";
    private static final String INSERT =
            "INSERT INTO platform_admin (user_id, created_at_epoch_millis, created_by) VALUES (?, ?, ?)";
    private static final String DELETE = "DELETE FROM platform_admin WHERE user_id = ?";
    private static final String LOCK_GUARD = "UPDATE platform_admin_guard SET version = version + 1 WHERE id = 1";
    /** The admin flag is global to the person, so every (tenant,user) row they stand in moves together. */
    private static final String BUMP_VERSIONS_FOR_USER =
            "UPDATE tenant_member_rbac SET version = version + 1 WHERE user_id = ?";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;

    public JdbcPlatformAdminStore(JdbcTemplate jdbc) {
        this(jdbc, new DataSourceTransactionManager(jdbc.getDataSource()));
    }

    public JdbcPlatformAdminStore(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    @Override
    public boolean exists(UUID userId) {
        Integer count = jdbc.queryForObject(EXISTS, Integer.class, userId.toString());
        return count != null && count > 0;
    }

    private boolean userExists(UUID userId) {
        Integer count = jdbc.queryForObject(USER_EXISTS, Integer.class, userId.toString());
        return count != null && count > 0;
    }

    @Override
    public List<UUID> list() {
        List<UUID> out = new ArrayList<>();
        for (String id : jdbc.queryForList(LIST, String.class)) {
            out.add(UUID.fromString(id));
        }
        return List.copyOf(out);
    }

    public int count() {
        Integer count = jdbc.queryForObject(COUNT, Integer.class);
        return count == null ? 0 : count;
    }

    @Override
    public void grant(UUID userId, String actor, Instant now) {
        transaction.executeWithoutResult(status -> {
            lock();
            if (!userExists(userId)) {
                throw new PlatformAdminUserNotFoundException("no account with id " + userId);
            }
            try {
                jdbc.update(INSERT, userId.toString(), now.toEpochMilli(), actor);
            } catch (DataAccessException raced) {
                if (ConstraintViolations.isUniqueViolationOnPlatformAdminUser(raced)) {
                    throw new PlatformAdminAlreadyExistsException(
                            "account " + userId + " is already a platform administrator");
                }
                throw raced;
            }
        });
    }

    @Override
    public void revokeUnlessLast(UUID userId) {
        transaction.executeWithoutResult(status -> {
            lock();
            if (!exists(userId)) {
                throw new PlatformAdminUserNotFoundException("no platform administrator with id " + userId);
            }
            if (count() <= 1) {
                throw new LastPlatformAdminException("the last platform administrator cannot be removed");
            }
            jdbc.update(DELETE, userId.toString());
        });
    }

    @Override
    public void bumpPermissionVersion(UUID userId) {
        transaction.executeWithoutResult(status -> jdbc.update(BUMP_VERSIONS_FOR_USER, userId.toString()));
    }

    private void lock() {
        if (jdbc.update(LOCK_GUARD) == 0) {
            throw new IllegalStateException("platform administrator guard row is missing");
        }
    }
}

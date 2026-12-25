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
package com.lightningpom.pipeline.controlplane.controller;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Seeds the built-in tenant roles in the standalone tenant for pipeline tests.
 *
 * <p>In a real deployment identity-access runs {@code RbacBootstrapRunner} once and copies the built-in
 * roles into every tenant; the public trigger doors then read the creator's dynamic permission snapshot and
 * expect its actions to be there. A pipeline-only test database never starts identity, so the roles have to
 * exist first: {@code JdbcUserStore.save} mirrors a member's legacy role into {@code member_role} only when
 * the tenant's {@code tenant_role} row is already present.
 */
final class PipelineTestRbac {

    private PipelineTestRbac() {}

    static void seedBuiltinRoles(JdbcTemplate jdbc, TenantId tenant, Instant now) {
        for (Role role : Role.values()) {
            String slug = role.name().toLowerCase(Locale.ROOT);
            String roleId = jdbc
                    .query(
                            "SELECT id FROM tenant_role WHERE tenant_id = ? AND slug = ?",
                            (rs, _) -> rs.getString(1),
                            tenant.value().toString(),
                            slug)
                    .stream()
                    .findFirst()
                    .orElseGet(() -> {
                        String id = UUID.randomUUID().toString();
                        jdbc.update(
                                "INSERT INTO tenant_role (id, tenant_id, template_id, slug, name_key, builtin,"
                                        + " version, created_at_epoch_millis, created_by)"
                                        + " VALUES (?, ?, NULL, ?, ?, 1, 0, ?, ?)",
                                id,
                                tenant.value().toString(),
                                slug,
                                "role." + slug,
                                now.toEpochMilli(),
                                "system");
                        return id;
                    });
            for (Action action : RoleBasedAuthorizer.grantsOf(role)) {
                jdbc.update(
                        "INSERT INTO tenant_role_action (tenant_id, role_id, action)"
                                + " SELECT ?, ?, ? WHERE NOT EXISTS (SELECT 1 FROM tenant_role_action"
                                + " WHERE tenant_id = ? AND role_id = ? AND action = ?)",
                        tenant.value().toString(),
                        roleId,
                        action.name(),
                        tenant.value().toString(),
                        roleId,
                        action.name());
            }
            for (ResourceType type : ResourceType.values()) {
                jdbc.update(
                        "INSERT INTO tenant_role_scope (tenant_id, role_id, resource_type, kind)"
                                + " SELECT ?, ?, ?, 'TENANT' WHERE NOT EXISTS (SELECT 1 FROM tenant_role_scope"
                                + " WHERE tenant_id = ? AND role_id = ? AND resource_type = ?)",
                        tenant.value().toString(),
                        roleId,
                        type.name(),
                        tenant.value().toString(),
                        roleId,
                        type.name());
            }
        }
    }
}

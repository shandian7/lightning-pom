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
package com.lightningpom.identity.infra.jdbc.identity.rbac;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.ResourceDirectory;
import com.lightningpom.core.security.ResourceType;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** One tenant-scoped key lookup per resource type; only types with a stable row id are queried. */
public class JdbcResourceDirectory implements ResourceDirectory {

    private static final String SELECT_AGENT = "SELECT id FROM agent WHERE tenant_id = ? AND id IN (%s)";
    private static final String SELECT_ASSET = "SELECT id FROM asset WHERE tenant_id = ? AND id IN (%s)";
    private static final String SELECT_SCRIPT = "SELECT id FROM script WHERE tenant_id = ? AND id IN (%s)";
    private static final String SELECT_BUILD_CONFIG = "SELECT id FROM build_config WHERE tenant_id = ? AND id IN (%s)";
    private static final String SELECT_DOCKER_REGISTRY =
            "SELECT id FROM docker_registry WHERE tenant_id = ? AND id IN (%s)";
    private static final String SELECT_GIT_REPOSITORY =
            "SELECT id FROM git_repository WHERE tenant_id = ? AND id IN (%s)";
    private static final String SELECT_MEMBERSHIP =
            "SELECT user_id FROM app_membership WHERE tenant_id = ? AND user_id IN (%s)";
    private static final String SELECT_USER_IDENTITY =
            "SELECT user_id FROM app_membership WHERE tenant_id = ? AND user_id IN (%s)";

    private static final Map<ResourceType, Table> TABLES = Map.of(
            ResourceType.AGENT, new Table("agent", "id", SELECT_AGENT),
            ResourceType.ASSET, new Table("asset", "id", SELECT_ASSET),
            ResourceType.SCRIPT, new Table("script", "id", SELECT_SCRIPT),
            ResourceType.BUILD_CONFIG, new Table("build_config", "id", SELECT_BUILD_CONFIG),
            ResourceType.DOCKER_REGISTRY, new Table("docker_registry", "id", SELECT_DOCKER_REGISTRY),
            ResourceType.GIT_REPOSITORY, new Table("git_repository", "id", SELECT_GIT_REPOSITORY),
            ResourceType.MEMBERSHIP, new Table("app_membership", "user_id", SELECT_MEMBERSHIP),
            ResourceType.USER_IDENTITY, new Table("app_membership", "user_id", SELECT_USER_IDENTITY));

    private final JdbcTemplate jdbc;

    public JdbcResourceDirectory(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Set<UUID> missing(TenantId tenant, ResourceType type, Set<UUID> ids) {
        if (ids.isEmpty() || !type.hasDirectory()) {
            return Set.of();
        }
        Table table = TABLES.get(type);
        if (table == null) {
            return Set.of();
        }
        List<Object> args = new ArrayList<>(ids.size() + 1);
        args.add(tenant.toString());
        for (UUID id : ids) {
            args.add(id.toString());
        }
        String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
        String sql = table.sql().formatted(placeholders);
        Set<String> found = new LinkedHashSet<>(jdbc.queryForList(sql, String.class, args.toArray()));
        Set<UUID> missing = new LinkedHashSet<>();
        for (UUID id : ids) {
            if (!found.contains(id.toString())) {
                missing.add(id);
            }
        }
        return Set.copyOf(missing);
    }

    private record Table(String name, String column, String sql) {}
}

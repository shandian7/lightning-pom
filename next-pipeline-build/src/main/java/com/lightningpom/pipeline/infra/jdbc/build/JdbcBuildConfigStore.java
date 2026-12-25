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
package com.lightningpom.pipeline.infra.jdbc.build;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildConfigNameTakenException;
import com.lightningpom.core.build.BuildType;
import com.lightningpom.core.build.GitRepositoryNotFoundException;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigHasRunsException;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import com.lightningpom.platform.infra.jdbc.PagedQuery;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/** The configuration rows. The command is stored as written; expansion belongs to the run, not the row. */
public class JdbcBuildConfigStore implements BuildConfigStore {

    private static final String COLUMNS =
            "tenant_id, id, name, repository_id, branch, build_command, build_type, dockerfile, image_tag,"
                    + " artifact_paths, retention_days,"
                    + " created_at_epoch_millis, created_by, updated_at_epoch_millis, updated_by, schedule_cron,"
                    + " new_commit_only";

    private static final String INSERT = "INSERT INTO build_config (" + COLUMNS + ")"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String UPDATE =
            "UPDATE build_config SET name = ?, repository_id = ?, branch = ?, build_command = ?, build_type = ?,"
                    + " dockerfile = ?, image_tag = ?, artifact_paths = ?, retention_days = ?,"
                    + " updated_at_epoch_millis = ?, updated_by = ?, schedule_cron = ?, new_commit_only = ?"
                    + " WHERE tenant_id = ? AND id = ? AND updated_at_epoch_millis = ?";

    private static final String SELECT_ALL =
            "SELECT " + COLUMNS + " FROM build_config WHERE tenant_id = ? ORDER BY name";

    private static final PagedQuery.ScopedTable PAGE =
            new PagedQuery.ScopedTable("build_config", COLUMNS, "created_by");

    @Override
    public PageResult<BuildConfig> page(
            TenantId tenant, ResolvedScope scope, String callerId, String query, PageRequest request) {
        return PagedQuery.fetchByName(
                jdbc, PAGE, new PagedQuery.ScopedSearch(tenant, scope, callerId, query, request), MAPPER);
    }

    private static final String SELECT_ONE = "SELECT " + COLUMNS + " FROM build_config WHERE tenant_id = ? AND id = ?";

    private static final String SELECT_BY_ID = "SELECT " + COLUMNS + " FROM build_config WHERE id = ?";

    private static final String SELECT_BY_NAME =
            "SELECT " + COLUMNS + " FROM build_config WHERE tenant_id = ? AND name = ?";

    private static final String SELECT_BY_REPOSITORY =
            "SELECT " + COLUMNS + " FROM build_config WHERE tenant_id = ? AND repository_id = ? ORDER BY name";

    private static final String DELETE = "DELETE FROM build_config WHERE tenant_id = ? AND id = ?";

    private final JdbcTemplate jdbc;

    public JdbcBuildConfigStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<BuildConfig> list(TenantId tenant) {
        return jdbc.query(SELECT_ALL, MAPPER, tenant.toString());
    }

    @Override
    public Optional<BuildConfig> findById(UUID id) {
        return jdbc.query(SELECT_BY_ID, MAPPER, id.toString()).stream().findFirst();
    }

    @Override
    public Optional<BuildConfig> find(TenantId tenant, UUID id) {
        return jdbc.query(SELECT_ONE, MAPPER, tenant.toString(), id.toString()).stream()
                .findFirst();
    }

    @Override
    public Optional<BuildConfig> findByName(TenantId tenant, String name) {
        return jdbc.query(SELECT_BY_NAME, MAPPER, tenant.toString(), name).stream()
                .findFirst();
    }

    @Override
    public List<BuildConfig> listByRepository(TenantId tenant, UUID repositoryId) {
        return jdbc.query(SELECT_BY_REPOSITORY, MAPPER, tenant.toString(), repositoryId.toString());
    }

    @Override
    public void create(BuildConfig config) {
        try {
            jdbc.update(
                    INSERT,
                    config.tenant().toString(),
                    config.id().toString(),
                    config.name(),
                    config.repositoryId().toString(),
                    config.branch(),
                    // A container build has no command; the column is NOT NULL, and the empty string is the
                    // honest value for "this build does not run one".
                    config.buildCommand() == null ? "" : config.buildCommand(),
                    config.type().name(),
                    config.dockerfile(),
                    config.imageTag(),
                    String.join("\n", config.artifactPaths()),
                    config.retentionDays(),
                    config.createdAt().toEpochMilli(),
                    config.createdBy(),
                    config.updatedAt().toEpochMilli(),
                    config.updatedBy(),
                    config.scheduleCron(),
                    config.newCommitOnly());
        } catch (DataAccessException e) {
            if (ConstraintViolations.isUniqueViolationOnName(e)) {
                throw new BuildConfigNameTakenException(
                        "a build configuration named " + config.name() + " already exists in this tenant");
            }
            if (ConstraintViolations.isForeignKeyViolationOnRepository(e)) {
                // The engine holds the reference since V50, so the repository row vanished between the use
                // case's existence check and this insert - the same answer that check would have given.
                throw new GitRepositoryNotFoundException("no repository " + config.repositoryId() + " in this tenant");
            }
            throw e;
        }
    }

    @Override
    public boolean update(BuildConfig config, Instant expectedUpdatedAt) {
        try {
            return jdbc.update(
                            UPDATE,
                            config.name(),
                            config.repositoryId().toString(),
                            config.branch(),
                            config.buildCommand() == null ? "" : config.buildCommand(),
                            config.type().name(),
                            config.dockerfile(),
                            config.imageTag(),
                            String.join("\n", config.artifactPaths()),
                            config.retentionDays(),
                            config.updatedAt().toEpochMilli(),
                            config.updatedBy(),
                            config.scheduleCron(),
                            config.newCommitOnly(),
                            config.tenant().toString(),
                            config.id().toString(),
                            expectedUpdatedAt.toEpochMilli())
                    > 0;
        } catch (DataAccessException e) {
            if (ConstraintViolations.isUniqueViolationOnName(e)) {
                throw new BuildConfigNameTakenException(
                        "a build configuration named " + config.name() + " already exists in this tenant");
            }
            if (ConstraintViolations.isForeignKeyViolationOnRepository(e)) {
                // An update that re-points the configuration races the repository's delete the same way a
                // create does; the key refuses it and this says so in the words the create uses.
                throw new GitRepositoryNotFoundException("no repository " + config.repositoryId() + " in this tenant");
            }
            throw e;
        }
    }

    @Override
    public boolean delete(TenantId tenant, UUID id) {
        try {
            return jdbc.update(DELETE, tenant.toString(), id.toString()) > 0;
        } catch (DataAccessException e) {
            if (ConstraintViolations.isBuildRunReferenceViolation(e)) {
                // V51 holds the reference: a configuration whose runs are the tenant's history is refused
                // rather than leaving those rows naming nothing. Deleting the runs first is the operator's
                // decision, not a cascade this delete should make for them.
                throw new BuildConfigHasRunsException(
                        "build configuration " + id + " still has runs; delete them first or keep the configuration");
            }
            throw e;
        }
    }

    private static final RowMapper<BuildConfig> MAPPER = (rs, _) -> {
        return new BuildConfig(
                UUID.fromString(rs.getString("id")),
                TenantId.parse(rs.getString("tenant_id")),
                rs.getString("name"),
                UUID.fromString(rs.getString("repository_id")),
                rs.getString("branch"),
                rs.getString("build_command"),
                BuildType.valueOf(rs.getString("build_type")),
                rs.getString("dockerfile"),
                rs.getString("image_tag"),
                List.of(rs.getString("artifact_paths").split("\n", -1)),
                rs.getInt("retention_days"),
                Instant.ofEpochMilli(rs.getLong("created_at_epoch_millis")),
                rs.getString("created_by"),
                Instant.ofEpochMilli(rs.getLong("updated_at_epoch_millis")),
                rs.getString("updated_by"),
                rs.getString("schedule_cron"),
                rs.getBoolean("new_commit_only"));
    };
}

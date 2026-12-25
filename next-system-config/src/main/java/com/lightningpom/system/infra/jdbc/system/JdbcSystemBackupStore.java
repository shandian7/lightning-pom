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
package com.lightningpom.system.infra.jdbc.system;

import com.lightningpom.core.system.SystemBackup;
import com.lightningpom.core.system.SystemBackupStore;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/** The platform's backup register. There is no tenant predicate because the table has no tenant. */
public class JdbcSystemBackupStore implements SystemBackupStore {

    private static final String COLUMNS =
            "id, format_version, created_at_epoch_millis, size_bytes, sha256, storage_path, remote_key, status, created_by, note";

    private static final String SELECT = "SELECT " + COLUMNS + " FROM system_backup";
    private static final String INSERT =
            "INSERT INTO system_backup (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
    private static final String UPDATE_STATUS = "UPDATE system_backup SET status = ? WHERE id = ?";
    private static final String DELETE = "DELETE FROM system_backup WHERE id = ?";

    private final JdbcTemplate jdbc;

    public JdbcSystemBackupStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<SystemBackup> list() {
        return jdbc.query(SELECT + " ORDER BY created_at_epoch_millis DESC, id DESC", MAPPER);
    }

    @Override
    public Optional<SystemBackup> find(UUID id) {
        return jdbc.query(SELECT + " WHERE id = ?", MAPPER, id.toString()).stream()
                .findFirst();
    }

    @Override
    public void create(SystemBackup backup) {
        jdbc.update(
                INSERT,
                backup.id().toString(),
                backup.formatVersion(),
                backup.createdAt().toEpochMilli(),
                backup.sizeBytes(),
                backup.sha256(),
                backup.storagePath(),
                backup.remoteKey(),
                backup.status().name(),
                backup.createdBy(),
                backup.note());
    }

    @Override
    public void updateStatus(UUID id, SystemBackup.Status status) {
        jdbc.update(UPDATE_STATUS, status.name(), id.toString());
    }

    @Override
    public void delete(UUID id) {
        jdbc.update(DELETE, id.toString());
    }

    private static final RowMapper<SystemBackup> MAPPER = (rs, _) -> {
        return new SystemBackup(
                UUID.fromString(rs.getString("id")),
                rs.getInt("format_version"),
                Instant.ofEpochMilli(rs.getLong("created_at_epoch_millis")),
                rs.getLong("size_bytes"),
                rs.getString("sha256"),
                rs.getString("storage_path"),
                rs.getString("remote_key"),
                SystemBackup.Status.valueOf(rs.getString("status")),
                rs.getString("created_by"),
                rs.getString("note"));
    };
}

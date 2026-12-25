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
package com.lightningpom.platform.infra.jdbc.alert;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.alert.AlertChannel;
import com.lightningpom.core.alert.AlertChannelKind;
import com.lightningpom.core.alert.AlertChannelProvider;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.alert.AlertChannelTakenException;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import com.lightningpom.platform.infra.jdbc.PagedQuery;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * The channel rows. The config is the envelope the cipher produced; this adapter never sees a plaintext
 * password, URL token or signing secret.
 */
public class JdbcAlertChannelStore implements AlertChannelStore {

    private static final String COLUMNS = "tenant_id, id, name, kind, provider, endpoint_hint,"
            + " config_ciphertext, key_version, enabled, created_by, created_at_epoch_millis,"
            + " updated_by, updated_at_epoch_millis";

    private static final String INSERT =
            "INSERT INTO alert_channel (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String UPDATE = "UPDATE alert_channel SET name = ?, kind = ?, provider = ?,"
            + " endpoint_hint = ?, config_ciphertext = ?, key_version = ?, enabled = ?, updated_by = ?,"
            + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ?";

    private static final String SELECT_ONE = "SELECT " + COLUMNS + " FROM alert_channel WHERE tenant_id = ? AND id = ?";

    private static final String DELETE = "DELETE FROM alert_channel WHERE tenant_id = ? AND id = ?";

    private final JdbcTemplate jdbc;

    public JdbcAlertChannelStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public PageResult<AlertChannel> page(TenantId tenant, String query, PageRequest request) {
        String predicate = " FROM alert_channel WHERE tenant_id = ?";
        List<Object> args = new ArrayList<>();
        args.add(tenant.toString());
        if (query != null && !query.isBlank()) {
            predicate += " AND name LIKE ?";
            args.add("%" + query.trim() + "%");
        }
        return PagedQuery.fetch(
                jdbc,
                "SELECT COUNT(*)" + predicate,
                "SELECT " + COLUMNS + predicate + " ORDER BY name LIMIT ? OFFSET ?",
                MAPPER,
                request,
                args);
    }

    @Override
    public Optional<AlertChannel> find(TenantId tenant, UUID id) {
        return jdbc.query(SELECT_ONE, MAPPER, tenant.toString(), id.toString()).stream()
                .findFirst();
    }

    @Override
    public void create(AlertChannel channel) {
        try {
            jdbc.update(
                    INSERT,
                    channel.tenant().toString(),
                    channel.id().toString(),
                    channel.name(),
                    channel.kind().name(),
                    channel.provider() == null ? null : channel.provider().name(),
                    channel.endpointHint(),
                    channel.config().ciphertext(),
                    channel.config().keyVersion(),
                    channel.enabled(),
                    channel.createdBy(),
                    channel.createdAt().toEpochMilli(),
                    channel.updatedBy(),
                    channel.updatedAt().toEpochMilli());
        } catch (DataAccessException e) {
            if (ConstraintViolations.isUniqueViolationOnName(e)) {
                throw new AlertChannelTakenException(
                        "a channel named " + channel.name() + " already exists in this tenant");
            }
            throw e;
        }
    }

    @Override
    public void update(AlertChannel channel) {
        try {
            jdbc.update(
                    UPDATE,
                    channel.name(),
                    channel.kind().name(),
                    channel.provider() == null ? null : channel.provider().name(),
                    channel.endpointHint(),
                    channel.config().ciphertext(),
                    channel.config().keyVersion(),
                    channel.enabled(),
                    channel.updatedBy(),
                    channel.updatedAt().toEpochMilli(),
                    channel.tenant().toString(),
                    channel.id().toString());
        } catch (DataAccessException e) {
            if (ConstraintViolations.isUniqueViolationOnName(e)) {
                throw new AlertChannelTakenException(
                        "a channel named " + channel.name() + " already exists in this tenant");
            }
            throw e;
        }
    }

    @Override
    public boolean delete(TenantId tenant, UUID id) {
        return jdbc.update(DELETE, tenant.toString(), id.toString()) > 0;
    }

    private static final RowMapper<AlertChannel> MAPPER = (rs, _) -> {
        String provider = rs.getString("provider");
        return new AlertChannel(
                UUID.fromString(rs.getString("id")),
                TenantId.parse(rs.getString("tenant_id")),
                rs.getString("name"),
                AlertChannelKind.valueOf(rs.getString("kind")),
                provider == null ? null : AlertChannelProvider.valueOf(provider),
                rs.getString("endpoint_hint"),
                new SealedSecret(rs.getString("config_ciphertext"), rs.getInt("key_version")),
                rs.getBoolean("enabled"),
                rs.getString("created_by"),
                Instant.ofEpochMilli(rs.getLong("created_at_epoch_millis")),
                rs.getString("updated_by"),
                Instant.ofEpochMilli(rs.getLong("updated_at_epoch_millis")));
    };
}

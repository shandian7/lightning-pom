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
package com.lightningpom.asset.infra.jdbc.terminal;

import com.lightningpom.asset.core.terminal.TerminalTicket;
import com.lightningpom.asset.core.terminal.TerminalTicketStore;
import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * The JDBC ticket store. Consumption is a read followed by a delete on the same digest: two handshakes that
 * read the same row race on the delete, and only the one whose delete returns a row gets the ticket.
 */
public class JdbcTerminalTicketStore implements TerminalTicketStore {

    private static final String COLUMNS = "token_digest, tenant_id, user_id, asset_id, expires_at_epoch_millis,"
            + " created_at_epoch_millis, session_digest";

    private static final String INSERT = "INSERT INTO terminal_ticket (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?)";

    private static final String SELECT_LIVE =
            "SELECT " + COLUMNS + " FROM terminal_ticket" + " WHERE token_digest = ? AND expires_at_epoch_millis > ?";

    private static final String DELETE = "DELETE FROM terminal_ticket WHERE token_digest = ?";

    private static final String DELETE_EXPIRED = "DELETE FROM terminal_ticket WHERE expires_at_epoch_millis <= ?";

    private static final String COUNT_LIVE = "SELECT COUNT(*) FROM terminal_ticket"
            + " WHERE tenant_id = ? AND user_id = ? AND expires_at_epoch_millis > ?";

    private static final String DELETE_FOR_ASSET = "DELETE FROM terminal_ticket WHERE tenant_id = ? AND asset_id = ?";

    private final JdbcTemplate jdbc;

    public JdbcTerminalTicketStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void create(TerminalTicket ticket) {
        jdbc.update(DELETE_EXPIRED, ticket.createdAt().toEpochMilli());
        jdbc.update(
                INSERT,
                ticket.tokenDigest(),
                ticket.tenant().toString(),
                ticket.userId(),
                ticket.assetId().toString(),
                ticket.expiresAt().toEpochMilli(),
                ticket.createdAt().toEpochMilli(),
                ticket.sessionDigest());
    }

    @Override
    public Optional<TerminalTicket> consume(String tokenDigest, Instant now) {
        List<TerminalTicket> live = jdbc.query(SELECT_LIVE, MAPPER, tokenDigest, now.toEpochMilli());
        if (live.isEmpty()) {
            return Optional.empty();
        }
        return jdbc.update(DELETE, tokenDigest) == 1 ? Optional.of(live.getFirst()) : Optional.empty();
    }

    @Override
    public long liveCount(TenantId tenant, String userId, Instant now) {
        Long count = jdbc.queryForObject(COUNT_LIVE, Long.class, tenant.toString(), userId, now.toEpochMilli());
        return count == null ? 0 : count;
    }

    @Override
    public void deleteForAsset(TenantId tenant, UUID assetId) {
        jdbc.update(DELETE_FOR_ASSET, tenant.toString(), assetId.toString());
    }

    private static final RowMapper<TerminalTicket> MAPPER = (rs, _) -> {
        return new TerminalTicket(
                rs.getString("token_digest"),
                TenantId.parse(rs.getString("tenant_id")),
                rs.getString("user_id"),
                UUID.fromString(rs.getString("asset_id")),
                Instant.ofEpochMilli(rs.getLong("expires_at_epoch_millis")),
                Instant.ofEpochMilli(rs.getLong("created_at_epoch_millis")),
                rs.getString("session_digest"));
    };
}

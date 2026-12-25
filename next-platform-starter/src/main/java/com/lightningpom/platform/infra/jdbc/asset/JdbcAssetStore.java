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
package com.lightningpom.platform.infra.jdbc.asset;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetAuthType;
import com.lightningpom.core.asset.AssetNameTakenException;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import com.lightningpom.platform.infra.jdbc.PagedQuery;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

public class JdbcAssetStore implements AssetStore {

    private static final String COLUMNS =
            "tenant_id, id, name, host, port, username, auth_type, secret_ciphertext, key_version,"
                    + " host_key_fingerprint, remark, created_at_epoch_millis, created_by,"
                    + " updated_at_epoch_millis, updated_by";

    private static final String INSERT =
            "INSERT INTO asset (" + COLUMNS + ")" + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String SELECT_ONE = "SELECT " + COLUMNS + " FROM asset WHERE tenant_id = ? AND id = ?";

    private static final String SELECT_ALL = "SELECT " + COLUMNS + " FROM asset WHERE tenant_id = ? ORDER BY name";

    private static final PagedQuery.ScopedTable PAGE = new PagedQuery.ScopedTable("asset", COLUMNS, null);

    @Override
    public PageResult<Asset> page(
            TenantId tenant, ResolvedScope scope, String callerId, String query, PageRequest request) {
        return PagedQuery.fetchByName(
                jdbc, PAGE, new PagedQuery.ScopedSearch(tenant, scope, callerId, query, request), MAPPER);
    }

    /**
     * The revision behind the snapshot {@code expectedUpdatedAt} names. The timestamp alone is not a version:
     * two writes that land inside one millisecond store the same value, so the second one's update would still
     * match after the first. This read is where that snapshot gets the per-row counter that tells the two
     * writes apart.
     */
    private static final String SELECT_REVISION =
            "SELECT revision FROM asset WHERE tenant_id = ? AND id = ? AND updated_at_epoch_millis = ?";

    private static final String UPDATE = "UPDATE asset SET name = ?, host = ?, port = ?, username = ?,"
            + " auth_type = ?, secret_ciphertext = ?, key_version = ?, host_key_fingerprint = ?, remark = ?,"
            + " updated_at_epoch_millis = ?, updated_by = ?, revision = revision + 1"
            + " WHERE tenant_id = ? AND id = ? AND updated_at_epoch_millis = ? AND revision = ?";

    private static final String DELETE = "DELETE FROM asset WHERE tenant_id = ? AND id = ?";

    private final JdbcTemplate jdbc;

    public JdbcAssetStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Asset> find(TenantId tenant, UUID id) {
        return jdbc.query(SELECT_ONE, MAPPER, tenant.toString(), id.toString()).stream()
                .findFirst();
    }

    @Override
    public void create(Asset asset) {
        try {
            jdbc.update(
                    INSERT,
                    asset.tenant().toString(),
                    asset.id().toString(),
                    asset.name(),
                    asset.host(),
                    asset.port(),
                    asset.username(),
                    asset.authType().name(),
                    asset.secret().ciphertext(),
                    asset.secret().keyVersion(),
                    asset.hostKeyFingerprint(),
                    asset.remark(),
                    asset.createdAt().toEpochMilli(),
                    asset.createdBy(),
                    asset.updatedAt().toEpochMilli(),
                    asset.updatedBy());
        } catch (DataAccessException e) {
            if (ConstraintViolations.isUniqueViolationOnName(e)) {
                throw new AssetNameTakenException(
                        "an asset named " + asset.name() + " already exists in this" + " tenant");
            }
            throw e;
        }
    }

    @Override
    public boolean update(Asset asset, Instant expectedUpdatedAt) {
        long expectedMillis = expectedUpdatedAt.toEpochMilli();
        List<Long> revisions = jdbc.query(
                SELECT_REVISION,
                (resultSet, _) -> resultSet.getLong(1),
                asset.tenant().toString(),
                asset.id().toString(),
                expectedMillis);
        if (revisions.isEmpty()) {
            // The row the caller read no longer carries that snapshot: the same "someone else wrote first"
            // answer the timestamp predicate used to give on its own.
            return false;
        }
        long expectedRevision = revisions.getFirst();
        // The write keeps the caller's time unless that would leave the stored timestamp equal to the snapshot
        // it replaces. That equality is the defect this column exists for: the next writer compares against a
        // value the winning write did not move, so it matches and the first edit is lost. Advancing by the
        // smallest step the column can express keeps every successful write's token strictly newer than the
        // one it replaced, which is what makes the same-millisecond race decidable.
        long updatedMillis = Math.max(asset.updatedAt().toEpochMilli(), expectedMillis + 1);
        // revision is the second half of the same check: a write that lands between the read above and this
        // statement changes the counter, so this update matches no row and reports the conflict instead.
        return jdbc.update(
                        UPDATE,
                        asset.name(),
                        asset.host(),
                        asset.port(),
                        asset.username(),
                        asset.authType().name(),
                        asset.secret().ciphertext(),
                        asset.secret().keyVersion(),
                        asset.hostKeyFingerprint(),
                        asset.remark(),
                        updatedMillis,
                        asset.updatedBy(),
                        asset.tenant().toString(),
                        asset.id().toString(),
                        expectedMillis,
                        expectedRevision)
                == 1;
    }

    @Override
    public boolean delete(TenantId tenant, UUID id) {
        return jdbc.update(DELETE, tenant.toString(), id.toString()) > 0;
    }

    private static final RowMapper<Asset> MAPPER = (rs, _) -> {
        return new Asset(
                UUID.fromString(rs.getString("id")),
                TenantId.parse(rs.getString("tenant_id")),
                rs.getString("name"),
                rs.getString("host"),
                rs.getInt("port"),
                rs.getString("username"),
                AssetAuthType.valueOf(rs.getString("auth_type")),
                new SealedSecret(rs.getString("secret_ciphertext"), rs.getInt("key_version")),
                rs.getString("host_key_fingerprint"),
                rs.getString("remark"),
                Instant.ofEpochMilli(rs.getLong("created_at_epoch_millis")),
                rs.getString("created_by"),
                Instant.ofEpochMilli(rs.getLong("updated_at_epoch_millis")),
                rs.getString("updated_by"));
    };
}

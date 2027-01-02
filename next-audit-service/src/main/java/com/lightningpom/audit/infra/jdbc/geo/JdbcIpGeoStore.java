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
package com.lightningpom.audit.infra.jdbc.geo;

import com.lightningpom.audit.core.geo.IpGeoStore;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * The one platform-wide IP geo dataset row. Metadata and content live side by side; a status read takes
 * only the metadata columns so polling the revision never pulls the whole table text.
 */
public final class JdbcIpGeoStore implements IpGeoStore {

    public static final String DEFAULT_ID = "default";

    private static final String SELECT_META =
            "SELECT revision, source, file_name, row_count, size_bytes, updated_by, updated_at_epoch_millis"
                    + " FROM ip_geo_dataset WHERE id = ?";

    private static final String SELECT_CONTENT = "SELECT content FROM ip_geo_dataset WHERE id = ?";

    private static final String UPDATE = "UPDATE ip_geo_dataset SET revision = ?, source = ?, file_name = ?,"
            + " row_count = ?, size_bytes = ?, content = ?, updated_by = ?, updated_at_epoch_millis = ?"
            + " WHERE id = ?";

    private static final String INSERT = "INSERT INTO ip_geo_dataset (revision, source, file_name, row_count,"
            + " size_bytes, content, updated_by, updated_at_epoch_millis, id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final RowMapper<Meta> META_MAPPER = (rs, _) -> new Meta(
            rs.getString("revision"),
            rs.getString("source"),
            rs.getString("file_name"),
            rs.getInt("row_count"),
            rs.getLong("size_bytes"),
            rs.getString("updated_by"),
            rs.getLong("updated_at_epoch_millis"));

    private final JdbcTemplate jdbc;

    public JdbcIpGeoStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Metadata of the stored dataset, or empty when none has been imported. */
    @Override
    public Optional<Meta> meta() {
        return jdbc.query(SELECT_META, META_MAPPER, DEFAULT_ID).stream().findFirst();
    }

    /** The dataset text for {@code revision}, or empty when the row changed or vanished in between. */
    @Override
    public Optional<String> contentFor(String revision) {
        List<String> rows = jdbc.query(SELECT_CONTENT, (rs, _) -> rs.getString("content"), DEFAULT_ID);
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        Optional<Meta> current = meta();
        if (current.isEmpty() || !current.get().revision().equals(revision)) {
            return Optional.empty();
        }
        return Optional.of(rows.get(0));
    }

    /** Replaces the single dataset row. The api never deletes: an operator replaces by importing again. */
    @Override
    public void save(Meta meta, String content) {
        Object[] values = {
            meta.revision(),
            meta.source(),
            meta.fileName(),
            meta.rowCount(),
            meta.sizeBytes(),
            content,
            meta.updatedBy(),
            meta.updatedAtEpochMillis()
        };
        int updated = jdbc.update(UPDATE, appendId(values));
        if (updated == 0) {
            jdbc.update(INSERT, appendId(values));
        }
    }

    private static Object[] appendId(Object[] values) {
        Object[] withId = new Object[values.length + 1];
        System.arraycopy(values, 0, withId, 0, values.length);
        withId[values.length] = DEFAULT_ID;
        return withId;
    }
}

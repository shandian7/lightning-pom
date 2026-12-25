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

import com.lightningpom.core.system.SystemSettingsStore;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;

/** The installation's setting rows. No tenant predicate: the table has no tenant column. */
public class JdbcSystemSettingsStore implements SystemSettingsStore {

    private static final String SELECT_ALL = "SELECT config_key, config_value FROM system_config ORDER BY config_key";
    private static final String SELECT_VALUE = "SELECT config_value FROM system_config WHERE config_key = ?";
    private static final String COUNT_KEY = "SELECT COUNT(*) FROM system_config WHERE config_key = ?";
    private static final String UPDATE =
            "UPDATE system_config SET config_value = ?, updated_by = ?, updated_at_epoch_millis = ?"
                    + " WHERE config_key = ?";
    private static final String INSERT =
            "INSERT INTO system_config (config_key, config_value, updated_by, updated_at_epoch_millis)"
                    + " VALUES (?, ?, ?, ?)";

    private final JdbcTemplate jdbc;

    public JdbcSystemSettingsStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Map<String, String> readAll() {
        Map<String, String> out = new LinkedHashMap<>();
        jdbc.query(SELECT_ALL, rs -> {
            out.put(rs.getString("config_key"), rs.getString("config_value"));
        });
        return out;
    }

    @Override
    public Optional<String> read(String key) {
        List<String> values = jdbc.query(SELECT_VALUE, (rs, row) -> rs.getString(1), key);
        return values.isEmpty() ? Optional.empty() : Optional.ofNullable(values.getFirst());
    }

    @Override
    public void write(String key, String value, String actor, Instant now) {
        Integer existing = jdbc.queryForObject(COUNT_KEY, Integer.class, key);
        if (existing != null && existing > 0) {
            jdbc.update(UPDATE, value, actor, now.toEpochMilli(), key);
        } else {
            jdbc.update(INSERT, key, value, actor, now.toEpochMilli());
        }
    }
}

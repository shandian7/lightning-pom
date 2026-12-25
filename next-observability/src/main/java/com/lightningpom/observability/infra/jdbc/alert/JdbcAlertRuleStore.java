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
package com.lightningpom.observability.infra.jdbc.alert;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.alert.AlertRuleTakenException;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.observability.core.alert.AlertRule;
import com.lightningpom.observability.core.alert.AlertRuleStore;
import com.lightningpom.observability.core.alert.AlertRuleType;
import com.lightningpom.observability.core.alert.AlertSeverity;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import com.lightningpom.platform.infra.jdbc.PagedQuery;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * Rules and their two join tables. Owners and channels are read with one extra statement per row on a page,
 * which is bounded by the page size and keeps the write path one transaction with the rule row.
 */
public class JdbcAlertRuleStore implements AlertRuleStore {

    private static final String COLUMNS = "tenant_id, id, name, rule_type, severity, enabled, params_json,"
            + " repeat_minutes, resolve_after_clean, notify_on_resolve, silent_until_epoch_millis,"
            + " created_by, created_at_epoch_millis, updated_by, updated_at_epoch_millis";

    private static final String INSERT =
            "INSERT INTO alert_rule (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String UPDATE = "UPDATE alert_rule SET name = ?, rule_type = ?, severity = ?,"
            + " enabled = ?, params_json = ?, repeat_minutes = ?, resolve_after_clean = ?, notify_on_resolve = ?,"
            + " silent_until_epoch_millis = ?, updated_by = ?, updated_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND id = ?";

    private static final String UPDATE_IF_UNCHANGED = "UPDATE alert_rule SET name = ?, rule_type = ?, severity = ?,"
            + " enabled = ?, params_json = ?, repeat_minutes = ?, resolve_after_clean = ?, notify_on_resolve = ?,"
            + " silent_until_epoch_millis = ?, updated_by = ?, updated_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND id = ? AND updated_at_epoch_millis = ?";

    private static final String SELECT_ONE = "SELECT " + COLUMNS + " FROM alert_rule WHERE tenant_id = ? AND id = ?";

    private static final String DELETE = "DELETE FROM alert_rule WHERE tenant_id = ? AND id = ?";

    private static final String DELETE_OWNERS = "DELETE FROM alert_rule_owner WHERE tenant_id = ? AND rule_id = ?";
    private static final String DELETE_CHANNELS = "DELETE FROM alert_rule_channel WHERE tenant_id = ? AND rule_id = ?";
    private static final String COUNT_REFERENCED =
            "SELECT COUNT(*) FROM alert_rule_channel WHERE tenant_id = ? AND channel_id = ?";
    /**
     * One row, one tenant, five numbers. COALESCE keeps the empty tenant at zero instead of NULL: the caller
     * must not have to distinguish a missing row from an aggregate that found nothing.
     */
    private static final String SUMMARY = "SELECT COUNT(*) AS total,"
            + " COALESCE(SUM(CASE WHEN enabled = TRUE THEN 1 ELSE 0 END), 0) AS enabled,"
            + " COALESCE(SUM(CASE WHEN severity = 'CRITICAL' THEN 1 ELSE 0 END), 0) AS critical,"
            + " COALESCE(SUM(CASE WHEN severity = 'WARNING' THEN 1 ELSE 0 END), 0) AS warning,"
            + " COALESCE(SUM(CASE WHEN severity = 'INFO' THEN 1 ELSE 0 END), 0) AS info"
            + " FROM alert_rule WHERE tenant_id = ?";

    private static final String SILENCE = "UPDATE alert_rule SET silent_until_epoch_millis = ?, updated_by = ?,"
            + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ?";

    private static final String SILENCE_IF_UNCHANGED =
            "UPDATE alert_rule SET silent_until_epoch_millis = ?, updated_by = ?,"
                    + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ? AND updated_at_epoch_millis = ?";
    private static final String INSERT_OWNER =
            "INSERT INTO alert_rule_owner (tenant_id, rule_id, user_id) VALUES (?, ?, ?)";
    private static final String INSERT_CHANNEL =
            "INSERT INTO alert_rule_channel (tenant_id, rule_id, channel_id) VALUES (?, ?, ?)";

    private static final String OWNERS = "SELECT user_id FROM alert_rule_owner WHERE tenant_id = ? AND rule_id = ?";
    private static final String CHANNELS =
            "SELECT channel_id FROM alert_rule_channel WHERE tenant_id = ? AND rule_id = ?";

    private final JdbcTemplate jdbc;

    public JdbcAlertRuleStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public PageResult<AlertRule> page(TenantId tenant, PageRequest request) {
        PageResult<AlertRule> page = PagedQuery.fetch(
                jdbc,
                "SELECT COUNT(*) FROM alert_rule WHERE tenant_id = ?",
                "SELECT " + COLUMNS + " FROM alert_rule WHERE tenant_id = ? ORDER BY name LIMIT ? OFFSET ?",
                MAPPER,
                request,
                List.of(tenant.toString()));
        return page.map(this::withLinks);
    }

    private static final String ENABLED =
            "SELECT " + COLUMNS + " FROM alert_rule WHERE tenant_id = ? AND enabled = TRUE ORDER BY name";

    @Override
    public List<AlertRule> listEnabled(TenantId tenant) {
        return jdbc.query(ENABLED, MAPPER, tenant.toString()).stream()
                .map(this::withLinks)
                .toList();
    }

    @Override
    public Summary summary(TenantId tenant) {
        return jdbc.queryForObject(
                SUMMARY,
                (row, _) -> new Summary(
                        row.getInt("total"),
                        row.getInt("enabled"),
                        row.getInt("critical"),
                        row.getInt("warning"),
                        row.getInt("info")),
                tenant.toString());
    }

    @Override
    public Optional<AlertRule> find(TenantId tenant, UUID id) {
        return jdbc.query(SELECT_ONE, MAPPER, tenant.toString(), id.toString()).stream()
                .findFirst()
                .map(this::withLinks);
    }

    @Override
    public void create(AlertRule rule) {
        try {
            jdbc.update(INSERT, insertArgs(rule));
            writeLinks(rule);
        } catch (DataAccessException e) {
            if (ConstraintViolations.isUniqueViolationOnName(e)) {
                throw new AlertRuleTakenException("a rule named " + rule.name() + " already exists in this tenant");
            }
            throw e;
        }
    }

    @Override
    public void update(AlertRule rule) {
        try {
            jdbc.update(UPDATE, updateArgs(rule));
            jdbc.update(DELETE_OWNERS, rule.tenant().toString(), rule.id().toString());
            jdbc.update(DELETE_CHANNELS, rule.tenant().toString(), rule.id().toString());
            writeLinks(rule);
        } catch (DataAccessException e) {
            if (ConstraintViolations.isUniqueViolationOnName(e)) {
                throw new AlertRuleTakenException("a rule named " + rule.name() + " already exists in this tenant");
            }
            throw e;
        }
    }

    @Override
    public boolean delete(TenantId tenant, UUID id) {
        jdbc.update(DELETE_OWNERS, tenant.toString(), id.toString());
        jdbc.update(DELETE_CHANNELS, tenant.toString(), id.toString());
        return jdbc.update(DELETE, tenant.toString(), id.toString()) > 0;
    }

    @Override
    public boolean updateIfUnchanged(AlertRule rule, Instant expectedUpdatedAt) {
        try {
            boolean moved = jdbc.update(UPDATE_IF_UNCHANGED, updateIfUnchangedArgs(rule, expectedUpdatedAt)) == 1;
            if (!moved) {
                return false;
            }
            jdbc.update(DELETE_OWNERS, rule.tenant().toString(), rule.id().toString());
            jdbc.update(DELETE_CHANNELS, rule.tenant().toString(), rule.id().toString());
            writeLinks(rule);
            return true;
        } catch (DataAccessException e) {
            if (ConstraintViolations.isUniqueViolationOnName(e)) {
                throw new AlertRuleTakenException("a rule named " + rule.name() + " already exists in this tenant");
            }
            throw e;
        }
    }

    private static Object[] updateArgs(AlertRule rule) {
        return new Object[] {
            rule.name(),
            rule.type().name(),
            rule.severity().name(),
            rule.enabled(),
            AlertRuleParamsCodec.encode(rule.params()),
            rule.repeatMinutes(),
            rule.resolveAfterClean(),
            rule.notifyOnResolve(),
            rule.silentUntil() == null ? null : rule.silentUntil().toEpochMilli(),
            rule.updatedBy(),
            rule.updatedAt().toEpochMilli(),
            rule.tenant().toString(),
            rule.id().toString()
        };
    }

    private static Object[] updateIfUnchangedArgs(AlertRule rule, Instant expectedUpdatedAt) {
        Object[] base = updateArgs(rule);
        Object[] args = Arrays.copyOf(base, base.length + 1);
        args[base.length] = expectedUpdatedAt.toEpochMilli();
        return args;
    }

    @Override
    public boolean referencedByRules(TenantId tenant, UUID channelId) {
        Integer count = jdbc.queryForObject(COUNT_REFERENCED, Integer.class, tenant.toString(), channelId.toString());
        return count != null && count > 0;
    }

    @Override
    public void silence(TenantId tenant, UUID id, Instant silentUntil, String updatedBy, Instant now) {
        jdbc.update(
                SILENCE,
                silentUntil == null ? null : silentUntil.toEpochMilli(),
                updatedBy,
                now.toEpochMilli(),
                tenant.toString(),
                id.toString());
    }

    @Override
    public boolean silenceIfUnchanged(
            TenantId tenant, UUID id, Instant silentUntil, String updatedBy, Instant now, Instant expectedUpdatedAt) {
        return jdbc.update(
                        SILENCE_IF_UNCHANGED,
                        silentUntil == null ? null : silentUntil.toEpochMilli(),
                        updatedBy,
                        now.toEpochMilli(),
                        tenant.toString(),
                        id.toString(),
                        expectedUpdatedAt.toEpochMilli())
                == 1;
    }

    private Object[] insertArgs(AlertRule rule) {
        return new Object[] {
            rule.tenant().toString(),
            rule.id().toString(),
            rule.name(),
            rule.type().name(),
            rule.severity().name(),
            rule.enabled(),
            AlertRuleParamsCodec.encode(rule.params()),
            rule.repeatMinutes(),
            rule.resolveAfterClean(),
            rule.notifyOnResolve(),
            rule.silentUntil() == null ? null : rule.silentUntil().toEpochMilli(),
            rule.createdBy(),
            rule.createdAt().toEpochMilli(),
            rule.updatedBy(),
            rule.updatedAt().toEpochMilli()
        };
    }

    private void writeLinks(AlertRule rule) {
        for (UUID owner : rule.ownerIds()) {
            jdbc.update(INSERT_OWNER, rule.tenant().toString(), rule.id().toString(), owner.toString());
        }
        for (UUID channel : rule.channelIds()) {
            jdbc.update(INSERT_CHANNEL, rule.tenant().toString(), rule.id().toString(), channel.toString());
        }
    }

    private AlertRule withLinks(AlertRule rule) {
        List<UUID> owners = jdbc.query(
                OWNERS,
                (row, index) -> UUID.fromString(row.getString(1)),
                rule.tenant().toString(),
                rule.id().toString());
        List<UUID> channels = jdbc.query(
                CHANNELS,
                (row, index) -> UUID.fromString(row.getString(1)),
                rule.tenant().toString(),
                rule.id().toString());
        return new AlertRule(
                rule.id(),
                rule.tenant(),
                rule.name(),
                rule.type(),
                rule.severity(),
                rule.enabled(),
                rule.params(),
                rule.repeatMinutes(),
                rule.resolveAfterClean(),
                rule.notifyOnResolve(),
                rule.silentUntil(),
                owners,
                channels,
                rule.createdBy(),
                rule.createdAt(),
                rule.updatedBy(),
                rule.updatedAt());
    }

    private static final RowMapper<AlertRule> MAPPER = (rs, _) -> {
        AlertRuleType type = AlertRuleType.valueOf(rs.getString("rule_type"));
        long silent = rs.getLong("silent_until_epoch_millis");
        boolean silentNull = rs.wasNull();
        return new AlertRule(
                UUID.fromString(rs.getString("id")),
                TenantId.parse(rs.getString("tenant_id")),
                rs.getString("name"),
                type,
                AlertSeverity.valueOf(rs.getString("severity")),
                rs.getBoolean("enabled"),
                AlertRuleParamsCodec.decode(type, rs.getString("params_json")),
                rs.getInt("repeat_minutes"),
                rs.getInt("resolve_after_clean"),
                rs.getBoolean("notify_on_resolve"),
                silentNull ? null : Instant.ofEpochMilli(silent),
                new ArrayList<>(),
                new ArrayList<>(),
                rs.getString("created_by"),
                Instant.ofEpochMilli(rs.getLong("created_at_epoch_millis")),
                rs.getString("updated_by"),
                Instant.ofEpochMilli(rs.getLong("updated_at_epoch_millis")));
    };
}

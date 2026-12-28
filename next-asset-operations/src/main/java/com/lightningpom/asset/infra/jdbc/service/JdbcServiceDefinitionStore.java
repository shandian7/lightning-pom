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
package com.lightningpom.asset.infra.jdbc.service;

import com.lightningpom.asset.core.service.ServiceDefinition;
import com.lightningpom.asset.core.service.ServiceDefinitionStore;
import com.lightningpom.asset.core.service.ServiceNameTakenException;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.failure.Failures;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import com.lightningpom.platform.infra.jdbc.PagedQuery;
import com.lightningpom.platform.infra.jdbc.ScopeSql;
import com.lightningpom.protocol.ServiceProbe;
import com.lightningpom.protocol.ServiceProbeKind;
import com.lightningpom.protocol.ServiceRestartPolicy;
import com.lightningpom.protocol.ServiceRunMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * The service definition rows. The environment is the envelope the cipher produced (null when the service names
 * no variables); this adapter never sees a plaintext value. The name clash is the table's one unique index, so
 * any unique violation here is a name taken on the same agent.
 */
public class JdbcServiceDefinitionStore implements ServiceDefinitionStore {

    private static final String COLUMNS = "tenant_id, id, agent_id, name, run_mode, main_class, jvm_args, args,"
            + " command, script_id, working_directory, environment_ciphertext, environment_key_version,"
            + " restart_policy, auto_start, log_max_bytes, log_keep_files, probe_kind, probe_port, probe_path,"
            + " probe_interval_seconds, probe_failure_threshold, version, created_at_epoch_millis,"
            + " created_by, updated_at_epoch_millis, updated_by";

    private static final String INSERT = "INSERT INTO service_definition (" + COLUMNS + ") VALUES ("
            + "?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String UPDATE = "UPDATE service_definition SET name = ?, run_mode = ?, main_class = ?,"
            + " jvm_args = ?, args = ?, command = ?, script_id = ?, working_directory = ?, environment_ciphertext = ?,"
            + " environment_key_version = ?, restart_policy = ?, auto_start = ?, log_max_bytes = ?, log_keep_files = ?,"
            + " probe_kind = ?, probe_port = ?, probe_path = ?, probe_interval_seconds = ?,"
            + " probe_failure_threshold = ?, version = ?, updated_by = ?, updated_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND id = ?";

    private static final String SELECT_ONE =
            "SELECT " + COLUMNS + " FROM service_definition WHERE tenant_id = ? AND id = ?";

    private static final String SELECT_BY_AGENT =
            "SELECT " + COLUMNS + " FROM service_definition WHERE tenant_id = ? AND agent_id = ? ORDER BY name";

    private static final String DELETE = "DELETE FROM service_definition WHERE tenant_id = ? AND id = ?";

    private final JdbcTemplate jdbc;

    public JdbcServiceDefinitionStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public PageResult<ServiceDefinition> page(
            TenantId tenant, ResolvedScope scope, String callerId, PageRequest request) {
        // AGENT has no owner column: the scope key is agent_id and CUSTOM ids are agent ids. The callerId is
        // unused here (SELF does not apply to AGENT) but is bound into ScopeSql so the predicate shape stays
        // uniform with the other scoped stores.
        ScopeSql scoped = ScopeSql.of(scope, callerId, "agent_id", null);
        String predicate = " FROM service_definition WHERE tenant_id = ? AND " + scoped.sql();
        List<Object> args = new ArrayList<>();
        args.add(tenant.toString());
        args.addAll(scoped.args());
        return PagedQuery.fetch(
                jdbc,
                "SELECT COUNT(*)" + predicate,
                "SELECT " + COLUMNS + predicate + " ORDER BY name LIMIT ? OFFSET ?",
                MAPPER,
                request,
                args);
    }

    @Override
    public Optional<ServiceDefinition> find(TenantId tenant, UUID id) {
        return jdbc.query(SELECT_ONE, MAPPER, tenant.toString(), id.toString()).stream()
                .findFirst();
    }

    @Override
    public List<ServiceDefinition> listByAgent(TenantId tenant, UUID agentId) {
        return jdbc.query(SELECT_BY_AGENT, MAPPER, tenant.toString(), agentId.toString());
    }

    @Override
    public void create(ServiceDefinition definition) {
        try {
            jdbc.update(INSERT, params(definition));
        } catch (DataAccessException e) {
            Failures.rethrow(translate(e, definition));
        }
    }

    @Override
    public void update(ServiceDefinition definition) {
        ServiceProbe probe = definition.probe();
        try {
            jdbc.update(
                    UPDATE,
                    definition.name(),
                    definition.runMode().name(),
                    definition.mainClass(),
                    definition.jvmArgs(),
                    definition.args(),
                    definition.command(),
                    definition.scriptId() == null ? null : definition.scriptId().toString(),
                    definition.workingDirectory(),
                    definition.environment() == null
                            ? null
                            : definition.environment().ciphertext(),
                    definition.environment() == null
                            ? null
                            : definition.environment().keyVersion(),
                    definition.restartPolicy().name(),
                    definition.autoStart(),
                    definition.logMaxBytes(),
                    definition.logKeepFiles(),
                    probe.kind().name(),
                    probe.port() == 0 ? null : probe.port(),
                    probe.path(),
                    probe.intervalSeconds(),
                    probe.failureThreshold(),
                    definition.version(),
                    definition.updatedBy(),
                    definition.updatedAt().toEpochMilli(),
                    definition.tenant().toString(),
                    definition.id().toString());
        } catch (DataAccessException e) {
            Failures.rethrow(translate(e, definition));
        }
    }

    @Override
    public boolean delete(TenantId tenant, UUID id) {
        return jdbc.update(DELETE, tenant.toString(), id.toString()) > 0;
    }

    private static RuntimeException translate(DataAccessException e, ServiceDefinition definition) {
        if (ConstraintViolations.isUniqueViolation(e)) {
            return new ServiceNameTakenException(
                    "a service named " + definition.name() + " already exists on this agent");
        }
        return e;
    }

    private static Object[] params(ServiceDefinition d) {
        ServiceProbe probe = d.probe();
        return new Object[] {
            d.tenant().toString(),
            d.id().toString(),
            d.agentId().toString(),
            d.name(),
            d.runMode().name(),
            d.mainClass(),
            d.jvmArgs(),
            d.args(),
            d.command(),
            d.scriptId() == null ? null : d.scriptId().toString(),
            d.workingDirectory(),
            d.environment() == null ? null : d.environment().ciphertext(),
            d.environment() == null ? null : d.environment().keyVersion(),
            d.restartPolicy().name(),
            d.autoStart(),
            d.logMaxBytes(),
            d.logKeepFiles(),
            probe.kind().name(),
            probe.port() == 0 ? null : probe.port(),
            probe.path(),
            probe.intervalSeconds(),
            probe.failureThreshold(),
            d.version(),
            d.createdAt().toEpochMilli(),
            d.createdBy(),
            d.updatedAt().toEpochMilli(),
            d.updatedBy()
        };
    }

    private static ServiceProbe probe(ResultSet rs) throws SQLException {
        ServiceProbeKind kind = ServiceProbeKind.valueOf(rs.getString("probe_kind"));
        int port = rs.getInt("probe_port");
        boolean portNull = rs.wasNull();
        if (kind == ServiceProbeKind.NONE || portNull) {
            return ServiceProbe.none();
        }
        return new ServiceProbe(
                kind,
                port,
                rs.getString("probe_path"),
                rs.getInt("probe_interval_seconds"),
                rs.getInt("probe_failure_threshold"));
    }

    private static final RowMapper<ServiceDefinition> MAPPER = (rs, _) -> {
        String ciphertext = rs.getString("environment_ciphertext");
        String scriptId = rs.getString("script_id");
        return new ServiceDefinition(
                UUID.fromString(rs.getString("id")),
                TenantId.parse(rs.getString("tenant_id")),
                UUID.fromString(rs.getString("agent_id")),
                rs.getString("name"),
                ServiceRunMode.valueOf(rs.getString("run_mode")),
                rs.getString("main_class"),
                rs.getString("jvm_args"),
                rs.getString("args"),
                rs.getString("command"),
                scriptId == null ? null : UUID.fromString(scriptId),
                rs.getString("working_directory"),
                ciphertext == null ? null : new SealedSecret(ciphertext, rs.getInt("environment_key_version")),
                ServiceRestartPolicy.valueOf(rs.getString("restart_policy")),
                rs.getBoolean("auto_start"),
                rs.getLong("log_max_bytes"),
                rs.getInt("log_keep_files"),
                probe(rs),
                rs.getLong("version"),
                rs.getString("created_by"),
                Instant.ofEpochMilli(rs.getLong("created_at_epoch_millis")),
                rs.getString("updated_by"),
                Instant.ofEpochMilli(rs.getLong("updated_at_epoch_millis")));
    };
}

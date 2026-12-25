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
package com.lightningpom.pipeline.infra.jdbc.pipeline;

import com.lightningpom.pipeline.core.pipeline.PipelineSimulation;
import com.lightningpom.pipeline.core.pipeline.PipelineSimulationStore;
import java.time.Instant;
import org.springframework.jdbc.core.JdbcTemplate;

/** JDBC persistence for bounded, expiring pipeline simulation results. */
public class JdbcPipelineSimulationStore implements PipelineSimulationStore {

    private static final String INSERT_SIMULATION =
            "INSERT INTO pipeline_simulation (tenant_id, id, definition_id, request_json, result_json,"
                    + " created_at_epoch_millis, expires_at_epoch_millis) VALUES (?, ?, ?, ?, ?, ?, ?)";
    private static final String DELETE_EXPIRED_SIMULATIONS =
            "DELETE FROM pipeline_simulation WHERE expires_at_epoch_millis <= ?";

    private final JdbcTemplate jdbc;

    public JdbcPipelineSimulationStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void save(PipelineSimulation simulation) {
        jdbc.update(
                INSERT_SIMULATION,
                simulation.tenantId().toString(),
                simulation.id().toString(),
                simulation.definitionId().toString(),
                simulation.requestJson(),
                simulation.resultJson(),
                simulation.createdAt().toEpochMilli(),
                simulation.expiresAt().toEpochMilli());
    }

    @Override
    public int deleteExpired(Instant now) {
        return jdbc.update(DELETE_EXPIRED_SIMULATIONS, now.toEpochMilli());
    }
}

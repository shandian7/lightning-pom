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

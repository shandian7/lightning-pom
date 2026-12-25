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
package com.lightningpom.platform.infra.jdbc.saga;

import com.lightningpom.core.saga.SagaStep;
import com.lightningpom.core.saga.SagaStore;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** The saga ledger, stored in the same local schema as the services that use it. */
public final class JdbcSagaStore implements SagaStore {

    private static final String INSERT =
            "INSERT INTO saga_step (saga_id, step, operation, state, at_epoch_millis) VALUES (?, ?, ?, ?, ?)";

    private static final String SELECT = "SELECT saga_id, step, operation, state, at_epoch_millis"
            + " FROM saga_step WHERE saga_id = ? ORDER BY step";

    private final JdbcTemplate jdbc;

    public JdbcSagaStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void append(SagaStep step) {
        // A replay after a crash must not duplicate an attempt: the saga id and step are the identity.
        boolean already = steps(step.sagaId()).stream()
                .anyMatch(row -> row.step() == step.step() && row.state().equals(step.state()));
        if (already) {
            return;
        }
        jdbc.update(
                INSERT,
                step.sagaId().toString(),
                step.step(),
                step.operation(),
                step.state(),
                step.at().toEpochMilli());
    }

    @Override
    public List<SagaStep> steps(UUID sagaId) {
        return jdbc.query(
                SELECT,
                (rs, _) -> new SagaStep(
                        UUID.fromString(rs.getString("saga_id")),
                        rs.getInt("step"),
                        rs.getString("operation"),
                        rs.getString("state"),
                        Instant.ofEpochMilli(rs.getLong("at_epoch_millis"))),
                sagaId.toString());
    }
}

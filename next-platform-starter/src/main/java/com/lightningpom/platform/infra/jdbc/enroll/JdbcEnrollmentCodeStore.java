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
package com.lightningpom.platform.infra.jdbc.enroll;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.enroll.EnrollmentCodeStore;
import com.lightningpom.core.enroll.EnrollmentRecord;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import java.time.Instant;
import java.util.Optional;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

public class JdbcEnrollmentCodeStore implements EnrollmentCodeStore {

    private static final String INSERT =
            "INSERT INTO enrollment_code (tenant_id, digest, agent_name, created_by, expires_at_epoch_millis)"
                    + " VALUES (?, ?, ?, ?, ?)";

    private static final String SELECT =
            "SELECT tenant_id, digest, agent_name, created_by, expires_at_epoch_millis, redeemed_at_epoch_millis"
                    + " FROM enrollment_code WHERE digest = ?";

    /**
     * The guard is in the WHERE clause, not in application code: reading the row, checking it in
     * Java and then writing is a race that lets two enrollments share one code.
     */
    private static final String REDEEM = "UPDATE enrollment_code SET redeemed_at_epoch_millis = ?"
            + " WHERE digest = ? AND redeemed_at_epoch_millis IS NULL"
            + " AND expires_at_epoch_millis > ?";

    private final JdbcTemplate jdbc;

    public JdbcEnrollmentCodeStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void save(EnrollmentRecord record) {
        try {
            jdbc.update(
                    INSERT,
                    record.tenant().toString(),
                    record.digest(),
                    record.agentName(),
                    record.createdBy(),
                    record.expiresAt().toEpochMilli());
        } catch (DataAccessException e) {
            if (ConstraintViolations.isUniqueViolation(e)) {
                throw new IllegalStateException("enrollment digest already present", e);
            }
            throw e;
        }
    }

    @Override
    public Optional<EnrollmentRecord> find(String digest) {
        return jdbc.query(SELECT, MAPPER, digest).stream().findFirst();
    }

    @Override
    public Optional<EnrollmentRecord> redeem(String digest, Instant now) {
        int claimed = jdbc.update(REDEEM, now.toEpochMilli(), digest, now.toEpochMilli());
        return claimed == 1 ? find(digest) : Optional.empty();
    }

    private static final RowMapper<EnrollmentRecord> MAPPER = (rs, _) -> {
        long redeemed = rs.getLong("redeemed_at_epoch_millis");
        Instant redeemedAt = rs.wasNull() ? null : Instant.ofEpochMilli(redeemed);
        return new EnrollmentRecord(
                rs.getString("digest"),
                TenantId.parse(rs.getString("tenant_id")),
                rs.getString("agent_name"),
                rs.getString("created_by"),
                Instant.ofEpochMilli(rs.getLong("expires_at_epoch_millis")),
                redeemedAt);
    };
}

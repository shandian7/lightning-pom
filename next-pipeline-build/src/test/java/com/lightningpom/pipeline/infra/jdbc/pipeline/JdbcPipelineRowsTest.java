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

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The row mapper's enum vocabulary: a value this build does not know must name its column and value. */
class JdbcPipelineRowsTest {

    @Test
    void anUnknownStoredEnumNamesTheColumnAndValue(@TempDir Path dir) throws Exception {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("pipeline-rows.db"))) {
            fixture.jdbc().execute("CREATE TABLE enum_probe (status VARCHAR(32) NOT NULL)");
            fixture.jdbc().update("INSERT INTO enum_probe (status) VALUES ('FUTURE_STATUS')");

            try (Connection connection = fixture.dataSource().getConnection();
                    PreparedStatement statement = connection.prepareStatement("SELECT status FROM enum_probe");
                    ResultSet row = statement.executeQuery()) {
                assertTrue(row.next());

                IllegalStateException failure = assertThrows(
                        IllegalStateException.class,
                        () -> JdbcPipelineRows.enumValue(row, "status", PipelineRunStatus.class));

                assertTrue(failure.getMessage().contains("status"), failure.getMessage());
                assertTrue(failure.getMessage().contains("FUTURE_STATUS"), failure.getMessage());
                assertTrue(
                        failure.getMessage().contains(PipelineRunStatus.class.getSimpleName()), failure.getMessage());
            }
        }
    }

    @Test
    void aNullableEnumKeepsNullAndRefusesAnUnknownValue(@TempDir Path dir) throws Exception {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("pipeline-rows.db"))) {
            fixture.jdbc().execute("CREATE TABLE enum_probe (status VARCHAR(32) NULL)");
            fixture.jdbc().update("INSERT INTO enum_probe (status) VALUES (NULL), ('FUTURE_STATUS')");

            try (Connection connection = fixture.dataSource().getConnection();
                    PreparedStatement statement = connection.prepareStatement("SELECT status FROM enum_probe");
                    ResultSet row = statement.executeQuery()) {
                assertTrue(row.next());
                assertNull(JdbcPipelineRows.nullableEnumValue(row, "status", PipelineRunStatus.class));

                assertTrue(row.next());
                IllegalStateException failure = assertThrows(
                        IllegalStateException.class,
                        () -> JdbcPipelineRows.nullableEnumValue(row, "status", PipelineRunStatus.class));
                assertTrue(failure.getMessage().contains("FUTURE_STATUS"), failure.getMessage());
            }
        }
    }
}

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

import com.lightningpom.system.core.system.PlatformDatabase;
import java.nio.file.Path;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The installation's own database. The snapshot is SQLite's {@code VACUUM INTO}, which writes a consistent
 * copy without stopping the writer; whether this engine can snapshot at all is the caller's decision.
 */
public class JdbcPlatformDatabase implements PlatformDatabase {

    private static final String VACUUM_INTO = "VACUUM INTO '";

    private final JdbcTemplate jdbc;

    public JdbcPlatformDatabase(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public String vendorName() {
        return jdbc.execute((ConnectionCallback<String>) c -> c.getMetaData().getDatabaseProductName());
    }

    @Override
    public void snapshotTo(Path destination) {
        String quoted = destination.toAbsolutePath().toString().replace("'", "''");
        jdbc.execute(VACUUM_INTO + quoted + "'");
    }
}

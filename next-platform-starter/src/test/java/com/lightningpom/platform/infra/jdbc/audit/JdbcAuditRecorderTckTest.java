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
package com.lightningpom.platform.infra.jdbc.audit;

import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import com.lightningpom.platform.tck.AuditRecorderTck;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;

/** The standalone adapter through the audit chain conformance suite. */
class JdbcAuditRecorderTckTest extends AuditRecorderTck {

    @TempDir
    static Path dir;

    static SqliteFixture fixture;

    @BeforeAll
    static void migrate() {
        fixture = new SqliteFixture(dir.resolve("audit-tck.db"));
    }

    @AfterAll
    static void close() {
        fixture.close();
    }

    @Override
    protected AuditRecorder freshStore() {
        fixture.jdbc().update("DELETE FROM audit_outbox");
        fixture.jdbc().update("DELETE FROM audit_event");
        fixture.jdbc().update("DELETE FROM chain_head");
        return new JdbcAuditRecorder(fixture.jdbc(), DatabaseVendor.SQLITE);
    }
}

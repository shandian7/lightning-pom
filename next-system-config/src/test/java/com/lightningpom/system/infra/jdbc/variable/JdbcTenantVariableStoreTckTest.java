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
package com.lightningpom.system.infra.jdbc.variable;

import com.lightningpom.core.variable.TenantVariableStore;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import com.lightningpom.system.tck.TenantVariableStoreTck;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;

/** The standalone adapter through the tenant variable conformance suite. */
class JdbcTenantVariableStoreTckTest extends TenantVariableStoreTck {

    @TempDir
    static Path dir;

    static SqliteFixture fixture;

    @BeforeAll
    static void migrate() {
        fixture = new SqliteFixture(dir.resolve("tenant-variable-tck.db"));
    }

    @AfterAll
    static void close() {
        fixture.close();
    }

    @Override
    protected TenantVariableStore freshStore() {
        fixture.jdbc().update("DELETE FROM tenant_variable");
        return new JdbcTenantVariableStore(fixture.jdbc());
    }
}

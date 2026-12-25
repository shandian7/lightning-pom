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
package com.lightningpom.pipeline.infra.jdbc.build;

import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import com.lightningpom.pipeline.tck.BuildReleaseStoreTck;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** The standalone adapter through the release batch conformance suite. */
class JdbcBuildReleaseStoreTckTest extends BuildReleaseStoreTck {

    @TempDir
    static Path dir;

    static SqliteFixture fixture;

    @BeforeAll
    static void migrate() {
        fixture = new SqliteFixture(dir.resolve("build-release-tck.db"));
    }

    @AfterAll
    static void close() {
        BuildReleaseTckSeed.cleanup(fixture.jdbc());
        fixture.close();
    }

    @Override
    protected Fixture freshFixture() {
        fixture.jdbc().update("DELETE FROM build_release");
        fixture.jdbc().update("DELETE FROM build_release_batch");
        UUID[] ids = BuildReleaseTckSeed.seed(fixture.jdbc(), TENANT, BASE_INSTANT);
        BuildReleaseStore store = new JdbcBuildReleaseStore(
                fixture.jdbc(), new TransactionTemplate(new DataSourceTransactionManager(fixture.dataSource())));
        return new Fixture(store, ids[0], ids[1]);
    }
}

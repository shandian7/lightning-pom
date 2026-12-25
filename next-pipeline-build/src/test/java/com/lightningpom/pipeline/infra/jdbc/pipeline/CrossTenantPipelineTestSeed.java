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

import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.pipeline.core.pipeline.PipelineArtifactIndex;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineJson;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunIf;
import com.lightningpom.pipeline.core.pipeline.PipelineStageConfig;
import com.lightningpom.pipeline.core.pipeline.PipelineStageDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineStageExecution;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

final class CrossTenantPipelineTestSeed {

    static final Instant AT = Instant.parse("2026-11-30T10:00:00Z");

    private CrossTenantPipelineTestSeed() {}

    static Seed seed(SqliteFixture fixture) {
        return seed(new JdbcPipelineStore(
                fixture.jdbc(), DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource())));
    }

    static Seed seed(PipelineStore store) {
        TenantRuns parent = tenantRuns(store, UUID.randomUUID());
        TenantRuns child = tenantRuns(store, UUID.randomUUID());
        store.claimRun(child.tenantId(), child.run().id(), 0, "instance", AT.plusSeconds(90), AT);
        PipelineArtifactIndex artifact = new PipelineArtifactIndex(
                UUID.randomUUID(),
                child.tenantId(),
                child.run().id(),
                child.stage().id(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                1,
                UUID.randomUUID(),
                "artifacts/config/1",
                "config/1/manifest.txt",
                "a".repeat(64),
                1,
                12,
                AT.plusSeconds(3600),
                AT);
        store.createArtifact(artifact, 1);
        store.finishRun(child.tenantId(), child.run().id(), 1, PipelineRunStatus.SUCCEEDED, null, null, AT);
        return new Seed(store, parent, child, artifact);
    }

    private static TenantRuns tenantRuns(PipelineStore store, UUID tenantId) {
        UUID definitionId = UUID.randomUUID();
        PipelineStageConfig config = PipelineStageConfig.build(UUID.randomUUID());
        PipelineStageDefinition stageDefinition = new PipelineStageDefinition(
                UUID.randomUUID(),
                tenantId,
                definitionId,
                "build-app",
                PipelineStageKind.BUILD,
                0,
                1,
                config,
                PipelineJson.writeConfig(config),
                PipelineFailurePolicy.STOP,
                PipelineRunIf.ON_SUCCESS,
                2100,
                true,
                null,
                AT,
                AT);
        PipelineDefinition definition = new PipelineDefinition(
                definitionId,
                tenantId,
                "cross-tenant",
                "",
                true,
                1,
                1,
                "owner",
                AT,
                "owner",
                AT,
                null,
                List.of(stageDefinition));
        store.createDefinition(definition);
        PipelineRun run = store.createRun(
                        definition,
                        new PipelineRun(
                                UUID.randomUUID(),
                                tenantId,
                                definitionId,
                                1,
                                PipelineJson.writeSnapshot(PipelineDefinitionSnapshot.of(definition)),
                                1,
                                PipelineRunStatus.QUEUED,
                                PipelineTriggerSource.MANUAL,
                                "owner",
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                AT.plusSeconds(60),
                                null,
                                0,
                                AT,
                                AT))
                .run();
        PipelineStageRun stage = PipelineStageRun.aggregate(
                tenantId,
                run.id(),
                "build-app",
                PipelineStageStatus.QUEUED,
                AT,
                PipelineStageExecution.aggregate(1, null));
        store.createStage(stage, 0);
        return new TenantRuns(tenantId, definitionId, run, stage);
    }

    record Seed(PipelineStore store, TenantRuns parent, TenantRuns child, PipelineArtifactIndex artifact) {}

    record TenantRuns(UUID tenantId, UUID definitionId, PipelineRun run, PipelineStageRun stage) {}
}

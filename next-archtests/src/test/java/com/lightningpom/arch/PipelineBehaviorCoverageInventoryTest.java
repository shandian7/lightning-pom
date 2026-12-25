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
package com.lightningpom.arch;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The pipeline behaviours the gap list asks for, each pinned to the test that witnessed it. The modules
 * already carry the coverage; this guard is the thing that notices when a refactor deletes the witness
 * without replacing it. It intentionally checks markers rather than counts: one good test per behaviour
 * is the requirement, not a number that invites test inflation.
 */
class PipelineBehaviorCoverageInventoryTest {

    private static final Path ROOT = RepoTree.root();

    private record Witness(String behavior, String file, List<String> markers) {}

    @Test
    void everyPipelineBehaviorKeepsATestWitness() {
        List<Witness> witnesses = List.of(
                new Witness(
                        "join/quorum planning",
                        "next-pipeline-build/src/test/java/com/lightningpom/pipeline/core/pipeline/PipelineGraphPlannerTest.java",
                        List.of("QUORUM")),
                new Witness(
                        "approval quorum",
                        "next-pipeline-build/src/test/java/com/lightningpom/pipeline/core/usecase/DecidePipelineApprovalUseCaseTest.java",
                        List.of("quorum")),
                new Witness(
                        "chain dispatch",
                        "next-pipeline-build/src/test/java/com/lightningpom/pipeline/controlplane/pipeline/PipelineChainReconcilerTest.java",
                        List.of("chain")),
                new Witness(
                        "cross-tenant grant",
                        "next-pipeline-build/src/test/java/com/lightningpom/pipeline/core/usecase/ManagePipelineGrantsUseCaseTest.java",
                        List.of("INBOUND", "OUTBOUND")),
                new Witness(
                        "dry run",
                        "next-pipeline-build/src/test/java/com/lightningpom/pipeline/controlplane/controller/PipelineApiTest.java",
                        List.of("DRY_RUN")),
                new Witness(
                        "queue admission",
                        "next-pipeline-build/src/test/java/com/lightningpom/pipeline/infra/jdbc/pipeline/JdbcPipelineAdmissionStoreTest.java",
                        List.of("WAITING", "ADMITTED")),
                new Witness(
                        "stage retry",
                        "next-pipeline-build/src/test/java/com/lightningpom/pipeline/core/usecase/RetryPipelineStageUseCaseTest.java",
                        List.of("retry-1", "PipelineStageRetryRequest")),
                new Witness(
                        "active slot",
                        "next-pipeline-build/src/test/java/com/lightningpom/pipeline/infra/jdbc/pipeline/JdbcPipelineStoreTest.java",
                        List.of("activeSlots")),
                new Witness(
                        "mysql v2 slots",
                        "next-pipeline-build/src/test/java/com/lightningpom/pipeline/infra/jdbc/pipeline/MysqlPipelineStoreTest.java",
                        List.of("v2RunsOnOneConcurrencyKeyTakeDistinctSlotsAndReleaseThem")),
                new Witness(
                        "mysql skip locked",
                        "next-pipeline-build/src/test/java/com/lightningpom/pipeline/infra/jdbc/pipeline/MysqlPipelineStoreTest.java",
                        List.of("concurrentChainEventClaimsUseSkipLockedOnMysql")));
        for (Witness witness : witnesses) {
            Path file = ROOT.resolve(witness.file());
            assertTrue(Files.isRegularFile(file), witness.behavior() + ": missing witness " + witness.file());
            String text = RepoTree.read(file);
            assertFalse(text.isBlank(), witness.behavior() + ": witness is empty " + witness.file());
            for (String marker : witness.markers()) {
                assertTrue(
                        text.contains(marker),
                        witness.behavior() + ": " + witness.file() + " no longer mentions " + marker);
            }
        }
    }

    @Test
    void theConsoleKeepsItsPipelineBehaviourWitnesses() {
        List<Witness> witnesses = List.of(
                new Witness(
                        "grant page",
                        "ui/src/screens/pipeline/PipelineGrants.test.tsx",
                        List.of("approve", "pipeline-grants")),
                new Witness(
                        "run graph dry run and windowing",
                        "ui/src/screens/pipeline/PipelineRunGraph.test.tsx",
                        List.of("试运行", "共 151 个阶段")),
                new Witness(
                        "chain grant binding",
                        "ui/src/screens/pipeline/PipelineChains.test.tsx",
                        List.of("grantId", "跨租户授权")),
                new Witness(
                        "observer deep link refusal",
                        "ui/src/screens/Pipelines.test.tsx",
                        List.of("OBSERVER", "当前角色没有这一页的权限")),
                new Witness(
                        "portable template view",
                        "ui/src/screens/pipeline/PipelineTemplates.test.tsx",
                        List.of("portable", "placeholder")));
        for (Witness witness : witnesses) {
            Path file = ROOT.resolve(witness.file());
            assertTrue(Files.isRegularFile(file), witness.behavior() + ": missing witness " + witness.file());
            String text = RepoTree.read(file);
            for (String marker : witness.markers()) {
                assertTrue(
                        text.contains(marker),
                        witness.behavior() + ": " + witness.file() + " no longer mentions " + marker);
            }
        }
    }
}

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
package com.lightningpom.pipeline.core.pipeline;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.asset.core.script.Script;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.pipeline.PipelineApprovalPolicy;
import com.lightningpom.core.pipeline.PipelineConcurrency;
import com.lightningpom.core.pipeline.PipelineDagDisabledException;
import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineDependency;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineFormatUnsupportedException;
import com.lightningpom.core.pipeline.PipelineJoin;
import com.lightningpom.core.pipeline.PipelineLimitExceededException;
import com.lightningpom.core.pipeline.PipelineParameter;
import com.lightningpom.core.pipeline.PipelineReleaseTargetConfig;
import com.lightningpom.core.pipeline.PipelineRetry;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineSubPipeline;
import com.lightningpom.core.script.ScriptKind;
import com.lightningpom.pipeline.client.ScriptStore;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PipelineGraphValidatorTest {

    private static final TenantId TENANT = new TenantId(UUID.randomUUID());
    private static final Instant NOW = Instant.parse("2026-11-27T10:00:00Z");
    private static final UUID BUILD = UUID.randomUUID();
    private static final UUID AGENT = UUID.randomUUID();
    private static final UUID SCRIPT = UUID.randomUUID();

    @Test
    void acceptsAnArbitraryDagWithTypedConditionsAndOutputs() {
        PipelineDraft draft = draft(
                stage(
                        "build-a",
                        0,
                        List.of(),
                        new PipelineStageOrchestration(
                                null,
                                PipelineJoin.all(),
                                null,
                                null,
                                null,
                                null,
                                List.of(new PipelineOutput(
                                        "digest",
                                        PipelineParameter.Type.STRING,
                                        "outputs.digest",
                                        false,
                                        "",
                                        Map.of(),
                                        PipelineMatrix.Collect.LIST)),
                                null,
                                null)),
                stage("build-b", 1, List.of(), PipelineStageOrchestration.empty()),
                stage(
                        "package",
                        2,
                        List.of("build-a", "build-b"),
                        new PipelineStageOrchestration(
                                "params.env == 'prod' && stages.build-a.outputs.digest == 'ok'",
                                PipelineJoin.all(),
                                null,
                                null,
                                null,
                                null,
                                List.of(new PipelineOutput(
                                        "bundle",
                                        PipelineParameter.Type.STRING,
                                        "artifacts.bundle",
                                        false,
                                        "",
                                        Map.of(),
                                        PipelineMatrix.Collect.LIST)),
                                null,
                                null)));

        assertDoesNotThrow(() -> validator(features(true, false)).validate(TENANT, draft));
    }

    @Test
    void requiresExplicitJoinOnlyWhenIndependentBranchesReconverge() {
        PipelineGraphValidator validator = validator(features(true, true));
        PipelineDraft.Stage first = stage("a", 0, List.of(), PipelineStageOrchestration.empty());
        PipelineDraft.Stage second = stage("b", 1, List.of(), PipelineStageOrchestration.empty());

        PipelineDraft.Stage implicitFanIn = stage("fan-in", 2, List.of("a", "b"), PipelineStageOrchestration.empty());
        assertThrows(
                PipelineGraphInvalidException.class,
                () -> validator.validate(TENANT, draft(first, second, implicitFanIn)));

        PipelineDraft.Stage explicitAll = stage("fan-in", 2, List.of("a", "b"), withJoin(PipelineJoin.all()));
        assertDoesNotThrow(() -> validator.validate(TENANT, draft(first, second, explicitAll)));
        PipelineDraft.Stage explicitAny =
                stage("fan-in", 2, List.of("a", "b"), withJoin(new PipelineJoin(PipelineJoin.Mode.ANY, null, false)));
        assertDoesNotThrow(() -> validator.validate(TENANT, draft(first, second, explicitAny)));

        PipelineDraft.Stage chained = stage("b", 1, List.of("a"), PipelineStageOrchestration.empty());
        PipelineDraft.Stage comparableFanIn = stage("fan-in", 2, List.of("a", "b"), PipelineStageOrchestration.empty());
        assertDoesNotThrow(() -> validator.validate(TENANT, draft(first, chained, comparableFanIn)));
    }

    @Test
    void rejectsCyclesDanglingEdgesDisabledDependenciesAndFinalizerEdges() {
        PipelineGraphValidator validator = validator(features(true, false));

        assertThrows(
                PipelineGraphInvalidException.class,
                () -> validator.validate(
                        TENANT,
                        draft(
                                stage("a", 0, List.of("b"), PipelineStageOrchestration.empty()),
                                stage("b", 1, List.of("a"), PipelineStageOrchestration.empty()))));
        assertThrows(
                PipelineGraphInvalidException.class,
                () -> validator.validate(
                        TENANT, draft(stage("a", 0, List.of("missing"), PipelineStageOrchestration.empty()))));
        assertThrows(
                PipelineGraphInvalidException.class,
                () -> validator.validate(
                        TENANT,
                        draft(disabled("a", 0), stage("b", 1, List.of("a"), PipelineStageOrchestration.empty()))));
        assertDoesNotThrow(() -> validator.validate(
                TENANT,
                draft(
                        stage("a", 0, List.of(), PipelineStageOrchestration.empty()),
                        finalizer("cleanup", 1, List.of("a"), PipelineStageOrchestration.empty()))));
    }

    @Test
    void finalizerWithSeveralDependenciesNeedsAnExplicitJoin() {
        PipelineGraphValidator validator = validator(features(true, true));
        PipelineDraft.Stage first = stage("a", 0, List.of(), PipelineStageOrchestration.empty());
        PipelineDraft.Stage second = stage("b", 1, List.of(), PipelineStageOrchestration.empty());

        assertThrows(
                PipelineGraphInvalidException.class,
                () -> validator.validate(
                        TENANT,
                        draft(
                                first,
                                second,
                                finalizer("cleanup", 2, List.of("a", "b"), PipelineStageOrchestration.empty()))));
        assertDoesNotThrow(() -> validator.validate(
                TENANT,
                draft(first, second, finalizer("cleanup", 2, List.of("a", "b"), withJoin(PipelineJoin.all())))));
    }

    @Test
    void conditionsCannotReadAnOutputFromAnUnrelatedBranch() {
        PipelineGraphValidator validator = validator(features(true, true));
        PipelineOutput token = new PipelineOutput(
                "token",
                PipelineParameter.Type.STRING,
                "outputs.token",
                false,
                "",
                Map.of(),
                PipelineMatrix.Collect.LIST);
        PipelineDraft.Stage fork = stage("fork", 0, List.of(), PipelineStageOrchestration.empty());
        PipelineDraft.Stage left = stage(
                "left",
                1,
                List.of("fork"),
                new PipelineStageOrchestration(null, null, null, null, null, null, List.of(token), null, null));
        PipelineDraft.Stage right = stage("right", 2, List.of("fork"), PipelineStageOrchestration.empty());
        PipelineDraft.Stage joined = stage(
                "joined",
                3,
                List.of("left", "right"),
                withJoinAndWhen("stages.left.outputs.token == 'ok'", PipelineJoin.all()));
        PipelineDraft.Stage crossBranch = stage(
                "cross", 4, List.of("right"), withJoinAndWhen("stages.left.outputs.token == 'ok'", PipelineJoin.all()));

        assertDoesNotThrow(() -> validator.validate(TENANT, draft(fork, left, right, joined)));
        assertThrows(
                PipelineConditionInvalidException.class,
                () -> validator.validate(TENANT, draft(fork, left, right, crossBranch)));
    }

    @Test
    void rejectsV2ParallelGroupsAndUnavailableJoinModes() {
        PipelineGraphValidator validator = validator(features(true, false));
        PipelineDraft.Stage grouped = new PipelineDraft.Stage(
                "a",
                PipelineStageKind.BUILD,
                0,
                1,
                PipelineStageConfig.build(BUILD),
                PipelineJson.writeConfig(PipelineStageConfig.build(BUILD)),
                PipelineFailurePolicy.STOP_PIPELINE,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                "legacy",
                List.of(),
                PipelineStageOrchestration.empty());
        assertThrows(PipelineGraphInvalidException.class, () -> validator.validate(TENANT, draft(grouped)));

        PipelineDraft.Stage any = stage(
                "a",
                0,
                List.of(),
                new PipelineStageOrchestration(
                        null,
                        new PipelineJoin(PipelineJoin.Mode.ANY, null, false),
                        null,
                        null,
                        null,
                        null,
                        List.of(),
                        null,
                        null));
        PipelineDraft.Stage other = stage("b", 1, List.of("a"), PipelineStageOrchestration.empty());
        assertThrows(PipelineDagDisabledException.class, () -> validator.validate(TENANT, draft(any, other)));
    }

    @Test
    void conditionsFailClosedForUnknownOrDownstreamReferences() {
        PipelineGraphValidator validator = validator(features(true, false));
        PipelineDraft.Stage first = stage(
                "a",
                0,
                List.of(),
                new PipelineStageOrchestration(
                        "stages.b.status == 'SUCCEEDED'",
                        PipelineJoin.all(),
                        null,
                        null,
                        null,
                        null,
                        List.of(),
                        null,
                        null));
        PipelineDraft.Stage second = stage("b", 1, List.of("a"), PipelineStageOrchestration.empty());

        assertThrows(PipelineConditionInvalidException.class, () -> validator.validate(TENANT, draft(first, second)));
    }

    @Test
    void conditionAndAdvancedCapabilityFlagsAreIndependent() {
        PipelineDraft.Stage conditional = stage(
                "a",
                0,
                List.of(),
                new PipelineStageOrchestration(
                        "true", PipelineJoin.all(), null, null, null, null, List.of(), null, null));
        assertThrows(
                PipelineDagDisabledException.class,
                () -> validator(features(false, false)).validate(TENANT, draft(conditional)));

        PipelineMatrix matrix = matrix();
        PipelineDraft.Stage matrixStage = stage(
                "a",
                0,
                List.of(),
                new PipelineStageOrchestration(
                        null, PipelineJoin.all(), null, matrix, null, null, List.of(), null, null));
        assertThrows(
                PipelineDagDisabledException.class,
                () -> validator(features(true, false)).validate(TENANT, draft(matrixStage)));
    }

    @Test
    void definitionOptionLimitsAndParameterInvariantsAreEnforced() {
        PipelineGraphValidator validator = validator(allFeatures());
        PipelineDraft.Stage build = stage("a", 0, List.of(), PipelineStageOrchestration.empty());

        assertThrows(
                PipelineLimitExceededException.class, () -> validator.validate(TENANT, draft(options(0, 100, 86400))));
        assertThrows(
                PipelineLimitExceededException.class, () -> validator.validate(TENANT, draft(options(8, 501, 86400))));
        assertThrows(
                PipelineLimitExceededException.class, () -> validator.validate(TENANT, draft(options(8, 100, 59))));
        PipelineDefinitionOptions tooManyRuns = new PipelineDefinitionOptions(
                2,
                8,
                100,
                PipelineFailurePolicy.STOP_PIPELINE,
                86400,
                List.of(),
                new PipelineConcurrency("deploy", 101, 8, PipelineConcurrency.OnLimit.QUEUE, 3600, 5));
        assertThrows(PipelineLimitExceededException.class, () -> validator.validate(TENANT, draft(tooManyRuns, build)));
        PipelineDefinitionOptions failOnLimit = new PipelineDefinitionOptions(
                2,
                8,
                100,
                PipelineFailurePolicy.STOP_PIPELINE,
                86400,
                List.of(),
                new PipelineConcurrency("deploy", 4, 8, PipelineConcurrency.OnLimit.FAIL, 3600, 5));
        assertDoesNotThrow(() -> validator.validate(TENANT, draft(failOnLimit, build)));
        assertThrows(
                PipelineGraphInvalidException.class,
                () -> validator.validate(
                        TENANT,
                        draft(
                                new PipelineDefinitionOptions(
                                        2, 8, 100, PipelineFailurePolicy.STOP, 86400, List.of(), null),
                                build)));

        PipelineParameter requiredWithDefault =
                new PipelineParameter("env", PipelineParameter.Type.STRING, true, "prod", List.of(), "", false);
        PipelineParameter secretWithDefault =
                new PipelineParameter("token", PipelineParameter.Type.SECRET, false, "plain", List.of(), "", false);
        PipelineParameter duplicateEnum =
                new PipelineParameter("env", PipelineParameter.Type.STRING, false, null, List.of("a", "a"), "", false);
        for (PipelineParameter parameter : List.of(requiredWithDefault, secretWithDefault, duplicateEnum)) {
            PipelineDefinitionOptions invalid = new PipelineDefinitionOptions(
                    2, 8, 100, PipelineFailurePolicy.STOP_PIPELINE, 86400, List.of(parameter), null);
            assertThrows(PipelineGraphInvalidException.class, () -> validator.validate(TENANT, draft(invalid, build)));
        }

        PipelineDefinitionOptions duplicateNames = new PipelineDefinitionOptions(
                2,
                8,
                100,
                PipelineFailurePolicy.STOP_PIPELINE,
                86400,
                List.of(requiredWithDefault, requiredWithDefault),
                null);
        assertThrows(
                PipelineGraphInvalidException.class, () -> validator.validate(TENANT, draft(duplicateNames, build)));

        PipelineConcurrency concurrency =
                new PipelineConcurrency("deploy-${params.missing}", 1, 8, PipelineConcurrency.OnLimit.QUEUE, 3600, 5);
        PipelineDefinitionOptions unknownKey = new PipelineDefinitionOptions(
                2, 8, 100, PipelineFailurePolicy.STOP_PIPELINE, 86400, List.of(), concurrency);
        assertThrows(
                PipelineConditionInvalidException.class, () -> validator.validate(TENANT, draft(unknownKey, build)));
    }

    @Test
    void approvalRetryOutputAndFinalizerPoliciesAreEnforced() {
        PipelineGraphValidator validator = validator(allFeatures());
        UUID approver = UUID.randomUUID();
        PipelineStageConfig approvalConfig = PipelineStageConfig.approval(List.of(approver), 60, "FAIL");
        PipelineApprovalPolicy approval = new PipelineApprovalPolicy(PipelineApprovalPolicy.Scope.PIPELINE, 1, "FAIL");
        PipelineDraft.Stage approvalStage = custom(
                "approval",
                0,
                PipelineStageKind.APPROVAL,
                approvalConfig,
                PipelineRunIf.ON_SUCCESS,
                60,
                new PipelineStageOrchestration(
                        null, PipelineJoin.all(), null, null, null, null, List.of(), null, approval));
        assertDoesNotThrow(() -> validator.validate(TENANT, draft(approvalStage)));

        PipelineDraft.Stage approvalWithoutPolicy = custom(
                "approval",
                0,
                PipelineStageKind.APPROVAL,
                approvalConfig,
                PipelineRunIf.ON_SUCCESS,
                60,
                PipelineStageOrchestration.empty());
        assertThrows(
                PipelineGraphInvalidException.class, () -> validator.validate(TENANT, draft(approvalWithoutPolicy)));

        PipelineDraft.Stage badQuorum = custom(
                "approval",
                0,
                PipelineStageKind.APPROVAL,
                approvalConfig,
                PipelineRunIf.ON_SUCCESS,
                60,
                new PipelineStageOrchestration(
                        null,
                        PipelineJoin.all(),
                        null,
                        null,
                        null,
                        null,
                        List.of(),
                        null,
                        new PipelineApprovalPolicy(PipelineApprovalPolicy.Scope.BRANCH, 2, "FAIL")));
        assertThrows(PipelineGraphInvalidException.class, () -> validator.validate(TENANT, draft(badQuorum)));

        PipelineOutput retryable = new PipelineOutput(
                "retryable",
                PipelineParameter.Type.BOOLEAN,
                "outputs.retryable",
                false,
                "",
                Map.of(),
                PipelineMatrix.Collect.LIST);
        PipelineRetry retry = new PipelineRetry(
                3,
                PipelineRetry.Backoff.EXPONENTIAL,
                30,
                300,
                List.of(PipelineRetry.On.FAILED),
                "stages.a.outputs.retryable == true");
        PipelineDraft.Stage retrying = stage(
                "a",
                0,
                List.of(),
                new PipelineStageOrchestration(
                        null, PipelineJoin.all(), retry, null, null, null, List.of(retryable), null, null));
        assertDoesNotThrow(() -> validator.validate(TENANT, draft(retrying)));

        PipelineMatrix retryMatrix = new PipelineMatrix(
                Map.of("os", List.of("linux")),
                List.of(),
                List.of(),
                1,
                PipelineMatrix.FailureMode.ALL,
                null,
                1,
                PipelineMatrix.Collect.LIST);
        PipelineRetry instanceRetry = new PipelineRetry(
                2, PipelineRetry.Backoff.FIXED, 1, 30, List.of(PipelineRetry.On.FAILED), "matrix.os == 'linux'");
        PipelineDraft.Stage retryingInstance = stage(
                "a",
                0,
                List.of(),
                new PipelineStageOrchestration(
                        null, PipelineJoin.all(), instanceRetry, retryMatrix, null, null, List.of(), null, null));
        assertDoesNotThrow(() -> validator.validate(TENANT, draft(retryingInstance)));

        PipelineRetry invalidRetry = new PipelineRetry(11, PipelineRetry.Backoff.FIXED, 30, 10, List.of(), "1");
        PipelineDraft.Stage badRetry = stage(
                "a",
                0,
                List.of(),
                new PipelineStageOrchestration(
                        null, PipelineJoin.all(), invalidRetry, null, null, null, List.of(), null, null));
        assertThrows(PipelineLimitExceededException.class, () -> validator.validate(TENANT, draft(badRetry)));

        PipelineDraft.Stage approvalRetry = custom(
                "approval",
                0,
                PipelineStageKind.APPROVAL,
                approvalConfig,
                PipelineRunIf.ON_SUCCESS,
                60,
                new PipelineStageOrchestration(
                        null, PipelineJoin.all(), retry, null, null, null, List.of(), null, approval));
        assertThrows(PipelineGraphInvalidException.class, () -> validator.validate(TENANT, draft(approvalRetry)));

        PipelineDraft.Stage badOutput = stage(
                "a",
                0,
                List.of(),
                new PipelineStageOrchestration(
                        null,
                        PipelineJoin.all(),
                        null,
                        null,
                        null,
                        null,
                        List.of(new PipelineOutput(
                                "bad-name",
                                PipelineParameter.Type.STRING,
                                "outputs.value",
                                false,
                                "",
                                Map.of(),
                                PipelineMatrix.Collect.LIST)),
                        null,
                        null));
        assertThrows(PipelineGraphInvalidException.class, () -> validator.validate(TENANT, draft(badOutput)));

        PipelineDraft.Stage badFinalizer = custom(
                "cleanup",
                1,
                PipelineStageKind.BUILD,
                PipelineStageConfig.build(BUILD),
                PipelineRunIf.ALWAYS,
                60,
                PipelineStageOrchestration.empty());
        assertThrows(
                PipelineGraphInvalidException.class,
                () -> validator.validate(
                        TENANT, draft(stage("a", 0, List.of(), PipelineStageOrchestration.empty()), badFinalizer)));
    }

    @Test
    void instanceContextAndRepeatCollectionAreValidatedAtTheirActualScope() {
        PipelineGraphValidator validator = validator(allFeatures());
        PipelineMatrix matrix = new PipelineMatrix(
                Map.of("os", List.of("linux")),
                List.of(),
                List.of(),
                1,
                PipelineMatrix.FailureMode.ALL,
                null,
                1,
                PipelineMatrix.Collect.LIST);
        PipelineDraft.Stage invalidWhen = stage(
                "a",
                0,
                List.of(),
                new PipelineStageOrchestration(
                        "matrix.os == 'linux'", PipelineJoin.all(), null, matrix, null, null, List.of(), null, null));
        assertThrows(PipelineConditionInvalidException.class, () -> validator.validate(TENANT, draft(invalidWhen)));

        PipelineRepeat repeat = new PipelineRepeat(
                PipelineRepeat.Mode.FOR_EACH,
                "[1, 2]",
                null,
                null,
                2,
                2,
                "outputs.value",
                PipelineMatrix.FailureMode.ALL,
                1);
        PipelineDraft.Stage collected = stage(
                "a",
                0,
                List.of(),
                new PipelineStageOrchestration(
                        null,
                        PipelineJoin.all(),
                        null,
                        null,
                        repeat,
                        null,
                        List.of(new PipelineOutput(
                                "value",
                                PipelineParameter.Type.JSON,
                                "outputs.value",
                                false,
                                "",
                                Map.of(),
                                PipelineMatrix.Collect.LIST)),
                        null,
                        null));
        assertDoesNotThrow(() -> validator.validate(TENANT, draft(collected)));

        PipelineRepeat unknownCollect = new PipelineRepeat(
                repeat.mode(),
                repeat.items(),
                null,
                null,
                repeat.maxIterations(),
                repeat.maxParallel(),
                "missing",
                repeat.failureMode(),
                repeat.maxFailures());
        PipelineDraft.Stage invalidCollect = stage(
                "a",
                0,
                List.of(),
                new PipelineStageOrchestration(
                        null,
                        PipelineJoin.all(),
                        null,
                        null,
                        unknownCollect,
                        null,
                        collected.orchestration().outputs(),
                        null,
                        null));
        assertThrows(PipelineGraphInvalidException.class, () -> validator.validate(TENANT, draft(invalidCollect)));
    }

    @Test
    void matrixRepeatAndSubPipelinePoliciesAreEnforced() {
        PipelineGraphValidator validator = validator(allFeatures());
        PipelineMatrix matrix = matrix();
        PipelineDraft.Stage matrixStage = stage(
                "a",
                0,
                List.of(),
                new PipelineStageOrchestration(
                        null, PipelineJoin.all(), null, matrix, null, null, List.of(), null, null));
        assertDoesNotThrow(() -> validator.validate(TENANT, draft(matrixStage)));

        PipelineMatrix tooMany = new PipelineMatrix(
                Map.of("os", List.of("a", "b", "c")),
                List.of(),
                List.of(),
                2,
                PipelineMatrix.FailureMode.ALL,
                null,
                1,
                PipelineMatrix.Collect.LIST);
        PipelineDraft.Stage oversizedMatrix = stage(
                "a",
                0,
                List.of(),
                new PipelineStageOrchestration(
                        null, PipelineJoin.all(), null, tooMany, null, null, List.of(), null, null));
        assertThrows(PipelineLimitExceededException.class, () -> validator.validate(TENANT, draft(oversizedMatrix)));

        PipelineRepeat repeat = new PipelineRepeat(
                PipelineRepeat.Mode.FOR_EACH, "[1, 2]", null, null, 2, 2, null, PipelineMatrix.FailureMode.ALL, 1);
        PipelineDraft.Stage repeated = stage(
                "a",
                0,
                List.of(),
                new PipelineStageOrchestration(
                        null, PipelineJoin.all(), null, null, repeat, null, List.of(), null, null));
        assertDoesNotThrow(() -> validator.validate(TENANT, draft(repeated)));

        PipelineRepeat badWhile = new PipelineRepeat(
                PipelineRepeat.Mode.WHILE,
                null,
                "repeat.index < 2",
                null,
                2,
                2,
                null,
                PipelineMatrix.FailureMode.ALL,
                1);
        PipelineDraft.Stage badRepeat = stage(
                "a",
                0,
                List.of(),
                new PipelineStageOrchestration(
                        null, PipelineJoin.all(), null, null, badWhile, null, List.of(), null, null));
        assertThrows(PipelineGraphInvalidException.class, () -> validator.validate(TENANT, draft(badRepeat)));

        PipelineDefinition target = targetDefinition();
        PipelineStore store = PipelineStore.class.cast(Proxy.newProxyInstance(
                PipelineStore.class.getClassLoader(), new Class<?>[] {PipelineStore.class}, (proxy, method, args) -> {
                    if (method.getName().equals("findDefinition")) {
                        return Optional.of(target);
                    }
                    throw new UnsupportedOperationException(method.getName());
                }));
        PipelineGraphValidator subValidator = validator(allFeatures(), store);
        PipelineSubPipeline call = new PipelineSubPipeline(
                target.id().toString(), null, PipelineSubPipeline.Mode.SYNC, Map.of(), Map.of(), Map.of(), true);
        PipelineDraft.Stage subStage = custom(
                "child",
                0,
                PipelineStageKind.PIPELINE,
                PipelineStageConfig.empty(),
                PipelineRunIf.ON_SUCCESS,
                60,
                new PipelineStageOrchestration(
                        null, PipelineJoin.all(), null, null, null, call, List.of(), null, null));
        assertDoesNotThrow(() -> subValidator.validate(TENANT, draft(subStage)));

        PipelineDefinition baseTarget = targetDefinition();
        PipelineDefinition parameterTarget = new PipelineDefinition(
                baseTarget.id(),
                baseTarget.tenantId(),
                baseTarget.name(),
                baseTarget.description(),
                baseTarget.enabled(),
                baseTarget.definitionVersion(),
                baseTarget.nextRunNo(),
                baseTarget.createdBy(),
                baseTarget.createdAt(),
                baseTarget.updatedBy(),
                baseTarget.updatedAt(),
                baseTarget.deletedAt(),
                baseTarget.stages(),
                new PipelineDefinitionOptions(
                        2,
                        1,
                        1,
                        PipelineFailurePolicy.STOP_PIPELINE,
                        60,
                        List.of(new PipelineParameter(
                                "target", PipelineParameter.Type.STRING, false, null, List.of(), "", false)),
                        null));
        PipelineStore parameterStore = PipelineStore.class.cast(Proxy.newProxyInstance(
                PipelineStore.class.getClassLoader(), new Class<?>[] {PipelineStore.class}, (proxy, method, args) -> {
                    if (method.getName().equals("findDefinition")) {
                        return Optional.of(parameterTarget);
                    }
                    throw new UnsupportedOperationException(method.getName());
                }));
        PipelineSubPipeline matrixCall = new PipelineSubPipeline(
                parameterTarget.id().toString(),
                null,
                PipelineSubPipeline.Mode.SYNC,
                Map.of("target", "matrix.os"),
                Map.of(),
                Map.of(),
                true);
        PipelineDraft.Stage matrixSubStage = custom(
                "matrix-child",
                0,
                PipelineStageKind.PIPELINE,
                PipelineStageConfig.empty(),
                PipelineRunIf.ON_SUCCESS,
                60,
                new PipelineStageOrchestration(
                        null, PipelineJoin.all(), null, matrix, null, matrixCall, List.of(), null, null));
        assertDoesNotThrow(() -> validator(allFeatures(), parameterStore).validate(TENANT, draft(matrixSubStage)));

        PipelineSubPipeline wrongVersion = new PipelineSubPipeline(
                target.id().toString(), 99L, PipelineSubPipeline.Mode.SYNC, Map.of(), Map.of(), Map.of(), true);
        PipelineDraft.Stage wrongVersionStage = custom(
                "child",
                0,
                PipelineStageKind.PIPELINE,
                PipelineStageConfig.empty(),
                PipelineRunIf.ON_SUCCESS,
                60,
                new PipelineStageOrchestration(
                        null, PipelineJoin.all(), null, null, null, wrongVersion, List.of(), null, null));
        assertThrows(
                PipelineFormatUnsupportedException.class,
                () -> subValidator.validate(TENANT, draft(wrongVersionStage)));
        assertThrows(PipelineGraphInvalidException.class, () -> validator.validate(TENANT, draft(subStage)));
    }

    private static PipelineStageOrchestration withJoin(PipelineJoin join) {
        return new PipelineStageOrchestration(null, join, null, null, null, null, List.of(), null, null);
    }

    private static PipelineStageOrchestration withJoinAndWhen(String when, PipelineJoin join) {
        return new PipelineStageOrchestration(when, join, null, null, null, null, List.of(), null, null);
    }

    private static PipelineMatrix matrix() {
        return new PipelineMatrix(
                Map.of("os", List.of("linux", "darwin")),
                List.of(),
                List.of(),
                2,
                PipelineMatrix.FailureMode.ALL,
                null,
                1,
                PipelineMatrix.Collect.LIST);
    }

    private static PipelineDefinitionOptions options(int stages, int instances, int timeout) {
        return new PipelineDefinitionOptions(
                2, stages, instances, PipelineFailurePolicy.STOP_PIPELINE, timeout, List.of(), null);
    }

    private static PipelineDefinition targetDefinition() {
        PipelineStageConfig config = PipelineStageConfig.build(BUILD);
        PipelineStageDefinition stage = new PipelineStageDefinition(
                UUID.randomUUID(),
                TENANT.value(),
                UUID.randomUUID(),
                "build",
                PipelineStageKind.BUILD,
                0,
                1,
                config,
                PipelineJson.writeConfig(config),
                PipelineFailurePolicy.STOP,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                NOW,
                NOW);
        return new PipelineDefinition(
                UUID.randomUUID(),
                TENANT.value(),
                "target",
                "",
                true,
                1,
                1,
                "owner",
                NOW,
                "owner",
                NOW,
                null,
                List.of(stage));
    }

    @Test
    void releaseRetryNeedsEveryTargetToAllowReplacement() {
        PipelineGraphValidator validator = validator(allFeatures());
        PipelineDraft.Stage build = stage("build", 0, List.of(), PipelineStageOrchestration.empty());

        assertDoesNotThrow(() -> validator.validate(TENANT, draft(build, release(true))));
        assertThrows(
                PipelineGraphInvalidException.class, () -> validator.validate(TENANT, draft(build, release(false))));
    }

    private static PipelineDraft.Stage release(boolean replaceExisting) {
        PipelineStageConfig config = PipelineStageConfig.releaseV2(
                List.of("build"),
                List.of(new PipelineReleaseTargetConfig(AGENT, "root", "app", replaceExisting, null)),
                null,
                null);
        PipelineRetry retry =
                new PipelineRetry(2, PipelineRetry.Backoff.FIXED, 30, 30, List.of(PipelineRetry.On.FAILED), null);
        return new PipelineDraft.Stage(
                "release",
                PipelineStageKind.RELEASE,
                1,
                2,
                config,
                PipelineJson.writeConfig(config),
                PipelineFailurePolicy.STOP_PIPELINE,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                List.of(new PipelineDependency("build", "SUCCESS")),
                new PipelineStageOrchestration(
                        null, PipelineJoin.all(), retry, null, null, null, List.of(), null, null));
    }

    private static PipelineDraft.Stage custom(
            String key,
            int position,
            PipelineStageKind kind,
            PipelineStageConfig config,
            PipelineRunIf runIf,
            int timeout,
            PipelineStageOrchestration orchestration) {
        return new PipelineDraft.Stage(
                key,
                kind,
                position,
                1,
                config,
                PipelineJson.writeConfig(config),
                PipelineFailurePolicy.STOP_PIPELINE,
                runIf,
                timeout,
                true,
                null,
                List.of(),
                orchestration);
    }

    private static PipelineGraphValidator validator(PipelineFeatures features) {
        return validator(features, emptyStore());
    }

    private static PipelineGraphValidator validator(PipelineFeatures features, PipelineStore store) {
        PipelineValidator references = new PipelineValidator(
                returning(
                        BuildConfigStore.class,
                        Optional.of(new BuildConfig(
                                BUILD,
                                TENANT,
                                "app",
                                UUID.randomUUID(),
                                "main",
                                "mvn package",
                                List.of("target/app.jar"),
                                14,
                                NOW,
                                "owner",
                                NOW,
                                "owner"))),
                returning(
                        GitRepositoryStore.class,
                        Optional.of(new GitRepository(
                                UUID.randomUUID(),
                                TENANT,
                                "https://example.test/repo.git",
                                "owner",
                                new SealedSecret("ciphertext", 1),
                                "owner",
                                NOW))),
                returning(
                        ScriptStore.class,
                        Optional.of(new Script(
                                SCRIPT,
                                TENANT,
                                "clean",
                                "",
                                "echo ok",
                                "",
                                NOW,
                                "owner",
                                NOW,
                                "owner",
                                ScriptKind.SHELL))),
                null,
                agentStore(new AgentRecord(
                        new com.lightningpom.core.AgentId(AGENT), TENANT, "runner", "key", "1.0.0", NOW, NOW, null)),
                null);
        return new PipelineGraphValidator(references, store, features);
    }

    private static PipelineStore emptyStore() {
        return PipelineStore.class.cast(Proxy.newProxyInstance(
                PipelineStore.class.getClassLoader(), new Class<?>[] {PipelineStore.class}, (proxy, method, args) -> {
                    if (method.getName().equals("findDefinition")) {
                        return Optional.empty();
                    }
                    throw new UnsupportedOperationException(method.getName());
                }));
    }

    private static PipelineFeatures features(boolean conditions, boolean joins) {
        return new PipelineFeatures(true, true, joins, conditions, false, false, false, false, false, false, false);
    }

    private static PipelineFeatures allFeatures() {
        return new PipelineFeatures(true, true, true, true, true, true, true, false, false, false, false);
    }

    private static PipelineDraft draft(PipelineDraft.Stage... stages) {
        return draft(options(), stages);
    }

    private static PipelineDraft draft(PipelineDefinitionOptions options, PipelineDraft.Stage... stages) {
        return new PipelineDraft("graph", "", true, List.of(stages), options);
    }

    private static PipelineDefinitionOptions options() {
        return new PipelineDefinitionOptions(
                2,
                8,
                100,
                PipelineFailurePolicy.STOP_PIPELINE,
                86400,
                List.of(new PipelineParameter(
                        "env", PipelineParameter.Type.STRING, false, "prod", List.of(), "", false)),
                null);
    }

    private static PipelineDraft.Stage stage(
            String key, int position, List<String> dependencies, PipelineStageOrchestration orchestration) {
        return new PipelineDraft.Stage(
                key,
                PipelineStageKind.BUILD,
                position,
                1,
                PipelineStageConfig.build(BUILD),
                PipelineJson.writeConfig(PipelineStageConfig.build(BUILD)),
                PipelineFailurePolicy.STOP_PIPELINE,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                dependencies.stream()
                        .map(value -> new PipelineDependency(value, "SUCCESS"))
                        .toList(),
                orchestration);
    }

    private static PipelineDraft.Stage disabled(String key, int position) {
        return new PipelineDraft.Stage(
                key,
                PipelineStageKind.BUILD,
                position,
                1,
                PipelineStageConfig.build(BUILD),
                PipelineJson.writeConfig(PipelineStageConfig.build(BUILD)),
                PipelineFailurePolicy.STOP_PIPELINE,
                PipelineRunIf.ON_SUCCESS,
                60,
                false,
                null,
                List.of(),
                PipelineStageOrchestration.empty());
    }

    private static PipelineDraft.Stage finalizer(
            String key, int position, List<String> dependencies, PipelineStageOrchestration orchestration) {
        PipelineStageConfig config = PipelineStageConfig.script(SCRIPT, AGENT, Map.of(), Map.of(), Map.of());
        return new PipelineDraft.Stage(
                key,
                PipelineStageKind.SCRIPT,
                position,
                1,
                config,
                PipelineJson.writeConfig(config),
                PipelineFailurePolicy.STOP_PIPELINE,
                PipelineRunIf.ALWAYS,
                60,
                true,
                null,
                dependencies.stream()
                        .map(value -> new PipelineDependency(value, "SUCCESS"))
                        .toList(),
                orchestration);
    }

    private static AgentStore agentStore(AgentRecord agent) {
        return AgentStore.class.cast(Proxy.newProxyInstance(
                AgentStore.class.getClassLoader(), new Class<?>[] {AgentStore.class}, (proxy, method, args) -> {
                    if (method.getName().equals("find") || method.getName().equals("findById")) {
                        return Optional.of(agent);
                    }
                    throw new UnsupportedOperationException(method.getName());
                }));
    }

    private static <T> T returning(Class<T> type, Object value) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) -> {
            if (method.getName().equals("find")) {
                return value;
            }
            throw new UnsupportedOperationException(method.getName());
        }));
    }
}

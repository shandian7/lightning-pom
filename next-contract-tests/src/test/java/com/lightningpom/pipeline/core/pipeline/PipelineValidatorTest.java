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

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineReleaseTargetConfig;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.pipeline.client.ScriptStore;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** 保存与触发共用的结构、引用和环境变量安全校验。 */
class PipelineValidatorTest {

    private static final TenantId TENANT = new TenantId(UUID.randomUUID());
    private static final Instant NOW = Instant.parse("2026-11-25T10:00:00Z");
    private static final UUID BUILD = UUID.randomUUID();
    private static final UUID SCRIPT = UUID.randomUUID();
    private static final UUID AGENT = UUID.randomUUID();
    private static final UUID ASSET = UUID.randomUUID();
    private static final UUID CHANNEL = UUID.randomUUID();

    @Test
    void validBuildAndSingleAgentScriptAreAccepted() {
        PipelineValidator validator = validator();

        assertDoesNotThrow(() -> validator.validateSnapshot(TENANT, snapshot(build())));
        assertDoesNotThrow(() ->
                validator.validateSnapshot(TENANT, snapshot(script(Map.of("PATH", "/usr/bin"), Map.of()))));
    }

    @Test
    void kindSpecificFieldsCannotSmuggleSecretsOrAnotherStagesConfig() {
        PipelineValidator validator = validator();
        PipelineStageConfig buildWithEnvironment = new PipelineStageConfig(
                BUILD,
                null,
                null,
                List.of(),
                Map.of(),
                Map.of(),
                Map.of("DB_PASSWORD", "plain"),
                null,
                List.of(),
                List.of(),
                null,
                null,
                null,
                null,
                List.of(),
                null,
                null);
        PipelineStageConfig scriptWithChannel = new PipelineStageConfig(
                null, SCRIPT, AGENT, List.of(), Map.of(), Map.of(), Map.of(), null, List.of(), List.of(), null, null,
                CHANNEL, null, List.of(), null, null);
        PipelineStageConfig releaseWithEnvironment = new PipelineStageConfig(
                null,
                null,
                null,
                List.of(),
                Map.of(),
                Map.of(),
                Map.of("TOKEN", "plain"),
                "build-0",
                List.of(),
                List.of(target("apps/widget")),
                null,
                null,
                null,
                null,
                List.of(),
                null,
                null);
        PipelineStageConfig notifyWithSecretRef = new PipelineStageConfig(
                null,
                null,
                null,
                List.of(),
                Map.of(),
                Map.of("credential", ASSET.toString()),
                Map.of(),
                null,
                List.of(),
                List.of(),
                null,
                null,
                CHANNEL,
                "PIPELINE_RUN_RESULT",
                List.of(),
                null,
                null);

        assertThrows(
                StageRefInvalidException.class,
                () -> validator.validateSnapshot(
                        TENANT,
                        snapshot(stage(
                                "build",
                                PipelineStageKind.BUILD,
                                0,
                                buildWithEnvironment,
                                PipelineRunIf.ON_SUCCESS,
                                60,
                                true,
                                1))));
        assertThrows(
                StageRefInvalidException.class,
                () -> validator.validateSnapshot(
                        TENANT,
                        snapshot(stage(
                                "script",
                                PipelineStageKind.SCRIPT,
                                0,
                                scriptWithChannel,
                                PipelineRunIf.ON_SUCCESS,
                                60,
                                true,
                                1))));
        assertThrows(
                StageRefInvalidException.class,
                () -> validator.validateSnapshot(
                        TENANT,
                        snapshot(
                                build(0),
                                stage(
                                        "release",
                                        PipelineStageKind.RELEASE,
                                        1,
                                        releaseWithEnvironment,
                                        PipelineRunIf.ON_SUCCESS,
                                        60,
                                        true,
                                        1))));
        assertThrows(
                StageRefInvalidException.class,
                () -> validator.validateSnapshot(
                        TENANT,
                        snapshot(stage(
                                "notify",
                                PipelineStageKind.NOTIFY,
                                0,
                                notifyWithSecretRef,
                                PipelineRunIf.ON_SUCCESS,
                                60,
                                true,
                                1))));
    }

    @Test
    void scriptVariablesRejectPlaintextSecretLikeKeys() {
        PipelineValidator validator = validator();
        PipelineStageSnapshot script = stage(
                "script",
                PipelineStageKind.SCRIPT,
                0,
                PipelineStageConfig.script(SCRIPT, AGENT, Map.of("DB_PASSWORD", "plain"), Map.of(), Map.of()),
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                1);

        assertThrows(StageRefInvalidException.class, () -> validator.validateSnapshot(TENANT, snapshot(script)));
    }

    @Test
    void phaseOneReleaseTargetsCannotOverrideTheirUpstream() {
        PipelineValidator validator = validator();
        PipelineReleaseTargetConfig target =
                new PipelineReleaseTargetConfig(AGENT, "files", "apps/widget", false, "build-0");

        assertThrows(
                StageRefInvalidException.class,
                () -> validator.validateSnapshot(TENANT, snapshot(build(0), release("build-0", List.of(target)))));
    }

    @Test
    void emptyDisabledOversizedAndUnsupportedDefinitionsAreRefused() {
        PipelineValidator validator = new PipelineValidator(null, null, null, null, null, null);

        assertThrows(StageRefInvalidException.class, () -> validator.validateSnapshot(TENANT, snapshot()));
        assertThrows(StageRefInvalidException.class, () -> validator.validateSnapshot(TENANT, snapshot(disabled())));
        assertThrows(
                StageRefInvalidException.class,
                () -> validator.validateSnapshot(
                        TENANT,
                        snapshot(IntStream.range(0, PipelineValidator.MAX_STAGES + 1)
                                .mapToObj(index -> build(index))
                                .toList())));
        assertThrows(StageRefInvalidException.class, () -> validator.validateSnapshot(TENANT, snapshot(versionTwo())));
        assertThrows(StageRefInvalidException.class, () -> validator.validateSnapshot(TENANT, snapshot(approval())));
    }

    @Test
    void firstStageAndFinalizerRulesAreEnforcedBeforeDispatch() {
        PipelineValidator validator = validator();

        assertThrows(
                StageRefInvalidException.class, () -> validator.validateSnapshot(TENANT, snapshot(firstFailure())));
        assertThrows(
                StageRefInvalidException.class,
                () -> validator.validateSnapshot(TENANT, snapshot(build(0), buildFinalizer(1))));
    }

    @Test
    void releaseMustNameAnEarlierSuccessfulBuildCandidate() {
        PipelineValidator validator = validator();
        PipelineStageSnapshot release = stage(
                "release",
                PipelineStageKind.RELEASE,
                1,
                PipelineStageConfig.release("missing", List.of(), null, null),
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                1);

        assertThrows(
                StageRefInvalidException.class, () -> validator.validateSnapshot(TENANT, snapshot(build(0), release)));
    }

    @Test
    void releaseTargetsMustStayInsideARootAndBeNamedOnce() {
        PipelineValidator validator = validator();
        PipelineStageSnapshot build = build(0);

        assertThrows(
                StageRefInvalidException.class,
                () -> validator.validateSnapshot(
                        TENANT, snapshot(build, release("build-0", List.of(target("../escape"))))));
        assertThrows(
                StageRefInvalidException.class,
                () -> validator.validateSnapshot(
                        TENANT, snapshot(build, release("build-0", List.of(target("/absolute"))))));
        assertThrows(
                StageRefInvalidException.class,
                () -> validator.validateSnapshot(
                        TENANT,
                        snapshot(build, release("build-0", List.of(target("apps/widget"), target("apps/widget"))))));
        assertDoesNotThrow(() -> validator.validateSnapshot(
                TENANT, snapshot(build, release("build-0", List.of(target("apps/widget"))))));
    }

    @Test
    void notifyNeedsThePlatformTemplateAndItsOwnVariables() {
        PipelineValidator validator = validator();

        assertThrows(
                StageRefInvalidException.class,
                () -> validator.validateSnapshot(TENANT, snapshot(notify("CUSTOM_TEMPLATE", Map.of()))));
        assertThrows(
                StageRefInvalidException.class,
                () -> validator.validateSnapshot(
                        TENANT, snapshot(notify("PIPELINE_RUN_RESULT", Map.of("secret", "x")))));
        assertDoesNotThrow(() -> validator.validateSnapshot(
                TENANT, snapshot(notify("PIPELINE_RUN_RESULT", Map.of("pipelineName", "release")))));
    }

    private static PipelineStageSnapshot release(String upstream, List<PipelineReleaseTargetConfig> targets) {
        return stage(
                "release",
                PipelineStageKind.RELEASE,
                1,
                PipelineStageConfig.release(upstream, targets, null, null),
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                1);
    }

    private static PipelineReleaseTargetConfig target(String path) {
        return target(path, null);
    }

    private static PipelineReleaseTargetConfig target(String path, String upstreamStageKey) {
        return new PipelineReleaseTargetConfig(AGENT, "files", path, false, upstreamStageKey);
    }

    private static PipelineStageSnapshot notify(String templateId, Map<String, String> variables) {
        return stage(
                "notify",
                PipelineStageKind.NOTIFY,
                0,
                PipelineStageConfig.notify(CHANNEL, templateId, variables),
                // The first stage must run on success; NOTIFY is only allowed to be a finalizer after one.
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                1);
    }

    @Test
    void scriptEnvironmentRejectsPlaintextSecretLikeKeysAndMalformedSecretRefs() {
        PipelineValidator validator = validator();

        assertThrows(
                StageRefInvalidException.class,
                () -> validator.validateSnapshot(TENANT, snapshot(script(Map.of("db_password", "plain"), Map.of()))));
        assertThrows(
                StageRefInvalidException.class,
                () -> validator.validateSnapshot(
                        TENANT, snapshot(script(Map.of("PATH", "/usr/bin"), Map.of("credential", "not-a-uuid")))));
    }

    @Test
    void parallelGroupIsRejectedEvenWhenTheStructuralSnapshotIsOtherwiseValid() {
        PipelineValidator validator = validator();
        PipelineStageDefinition stage = new PipelineStageDefinition(
                UUID.randomUUID(),
                TENANT.value(),
                UUID.randomUUID(),
                "build",
                PipelineStageKind.BUILD,
                0,
                1,
                PipelineStageConfig.build(BUILD),
                PipelineJson.writeConfig(PipelineStageConfig.build(BUILD)),
                PipelineFailurePolicy.STOP,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                "group",
                NOW,
                NOW);

        assertThrows(StageRefInvalidException.class, () -> validator.validateDefinitions(TENANT, List.of(stage)));
    }

    @Test
    void phaseTwoFanoutApprovalParallelAndMultiUpstreamConfigsAreAccepted() {
        PipelineValidator validator = validator();
        PipelineStageSnapshot fanout = stage(
                "checks",
                PipelineStageKind.SCRIPT,
                0,
                PipelineStageConfig.scriptFanout(
                        SCRIPT, List.of(AGENT, UUID.randomUUID()), Map.of(), Map.of(), Map.of()),
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                1);
        PipelineStageSnapshot approval = stage(
                "approval",
                PipelineStageKind.APPROVAL,
                0,
                PipelineStageConfig.approval(List.of(UUID.randomUUID()), 60, "FAIL"),
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                1);
        PipelineStageSnapshot release = stage(
                "release",
                PipelineStageKind.RELEASE,
                2,
                PipelineStageConfig.releaseV2(
                        List.of("build-0", "build-1"),
                        List.of(target("apps/web-0", "build-0"), target("apps/web-1", "build-1")),
                        null,
                        null),
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                2);

        assertDoesNotThrow(() -> validator.validateSnapshot(TENANT, snapshot(fanout)));
        assertDoesNotThrow(() -> validator.validateSnapshot(TENANT, snapshot(approval)));
        assertDoesNotThrow(() -> validator.validateSnapshot(TENANT, snapshot(build(0), build(1), release)));
        assertDoesNotThrow(() -> validator.validateSnapshot(
                TENANT, snapshot(withGroup(build(0), "compile"), withGroup(build(1), "compile"))));
    }

    @Test
    void phaseTwoRejectsAmbiguousOrOversizedGroupsAndTargets() {
        PipelineValidator validator = validator();
        PipelineStageSnapshot releaseWithoutSource = stage(
                "release",
                PipelineStageKind.RELEASE,
                2,
                PipelineStageConfig.releaseV2(
                        List.of("build-0", "build-1"), List.of(target("apps/web", null)), null, null),
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                2);

        assertThrows(
                StageRefInvalidException.class,
                () -> validator.validateSnapshot(TENANT, snapshot(build(0), build(1), releaseWithoutSource)));
        assertThrows(
                StageRefInvalidException.class,
                () -> validator.validateSnapshot(TENANT, snapshot(withGroup(build(0), "compile"))));
        assertThrows(
                StageRefInvalidException.class,
                () -> validator.validateSnapshot(
                        TENANT,
                        snapshot(
                                withGroup(build(0), "compile"),
                                withGroup(build(1), "compile"),
                                withGroup(build(2), "compile"),
                                withGroup(build(3), "compile"),
                                withGroup(build(4), "compile"))));
    }

    private static PipelineStageSnapshot withGroup(PipelineStageSnapshot stage, String group) {
        return new PipelineStageSnapshot(
                stage.stageKey(),
                stage.kind(),
                stage.positionIndex(),
                stage.configVersion(),
                stage.config(),
                stage.failurePolicy(),
                stage.runIf(),
                stage.timeoutSeconds(),
                stage.enabled(),
                group);
    }

    private static PipelineValidator validator() {
        BuildConfig config = new BuildConfig(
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
                "owner");
        GitRepository repository = new GitRepository(
                UUID.randomUUID(),
                TENANT,
                "https://example.test/repo.git",
                "owner",
                new SealedSecret("ciphertext", 1),
                "owner",
                NOW);
        AgentRecord agent = new AgentRecord(new AgentId(AGENT), TENANT, "agent", "public-key", "0.1.0", NOW, NOW, null);
        return new PipelineValidator(
                returning(BuildConfigStore.class, Optional.of(config)),
                returning(GitRepositoryStore.class, Optional.of(repository)),
                returning(ScriptStore.class, Optional.of(new Object())),
                returning(AlertChannelStore.class, Optional.of(new Object())),
                returning(AgentStore.class, Optional.of(agent)),
                returning(AssetStore.class, Optional.of(new Object())));
    }

    private static <T> T returning(Class<T> type, Object value) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) -> {
            if (method.getName().equals("find") || method.getName().equals("findById")) {
                return value;
            }
            throw new UnsupportedOperationException(method.getName());
        }));
    }

    private static PipelineDefinitionSnapshot snapshot(PipelineStageSnapshot... stages) {
        return snapshot(List.of(stages));
    }

    private static PipelineDefinitionSnapshot snapshot(List<PipelineStageSnapshot> stages) {
        return new PipelineDefinitionSnapshot("pipeline", "", true, 1, stages);
    }

    @Test
    void timeoutsAreBoundedPerKind() {
        PipelineValidator validator = validator();

        assertThrows(
                StageRefInvalidException.class,
                () -> validator.validateSnapshot(
                        TENANT,
                        snapshot(stage(
                                "build",
                                PipelineStageKind.BUILD,
                                0,
                                PipelineStageConfig.build(BUILD),
                                PipelineRunIf.ON_SUCCESS,
                                59,
                                true,
                                1))));
        assertThrows(
                StageRefInvalidException.class,
                () -> validator.validateSnapshot(
                        TENANT,
                        snapshot(stage(
                                "script",
                                PipelineStageKind.SCRIPT,
                                0,
                                PipelineStageConfig.script(SCRIPT, AGENT, Map.of(), Map.of(), Map.of()),
                                PipelineRunIf.ON_SUCCESS,
                                601,
                                true,
                                1))));
    }

    @Test
    void aScriptNeedsALiveAgentAndABoundedEnvironment() {
        PipelineValidator noAgent = new PipelineValidator(
                returning(BuildConfigStore.class, Optional.of(new Object())),
                returning(GitRepositoryStore.class, Optional.of(new Object())),
                returning(ScriptStore.class, Optional.of(new Object())),
                returning(AlertChannelStore.class, Optional.of(new Object())),
                returning(AgentStore.class, Optional.empty()),
                returning(AssetStore.class, Optional.of(new Object())));
        assertThrows(
                StageRefInvalidException.class,
                () -> noAgent.validateSnapshot(TENANT, snapshot(script(Map.of("PATH", "/usr/bin"), Map.of()))));

        Map<String, String> tooMany = new java.util.HashMap<>();
        for (int index = 0; index <= PipelineValidator.MAX_ENVIRONMENT_ENTRIES; index++) {
            tooMany.put("VAR_" + index, "value");
        }
        assertThrows(
                StageRefInvalidException.class,
                () -> validator().validateSnapshot(TENANT, snapshot(script(tooMany, Map.of()))));
    }

    private static PipelineStageSnapshot build() {
        return build(0);
    }

    private static PipelineStageSnapshot build(int position) {
        return stage(
                "build-" + position,
                PipelineStageKind.BUILD,
                position,
                PipelineStageConfig.build(BUILD),
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                1);
    }

    private static PipelineStageSnapshot buildFinalizer(int position) {
        return stage(
                "build-finalizer",
                PipelineStageKind.BUILD,
                position,
                PipelineStageConfig.build(BUILD),
                PipelineRunIf.ALWAYS,
                60,
                true,
                1);
    }

    private static PipelineStageSnapshot disabled() {
        return stage(
                "disabled",
                PipelineStageKind.BUILD,
                0,
                PipelineStageConfig.build(BUILD),
                PipelineRunIf.ON_SUCCESS,
                60,
                false,
                1);
    }

    private static PipelineStageSnapshot versionTwo() {
        return stage(
                "build",
                PipelineStageKind.BUILD,
                0,
                PipelineStageConfig.build(BUILD),
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                2);
    }

    private static PipelineStageSnapshot approval() {
        return stage(
                "approval",
                PipelineStageKind.APPROVAL,
                0,
                PipelineStageConfig.build(BUILD),
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                1);
    }

    private static PipelineStageSnapshot firstFailure() {
        return stage(
                "notify",
                PipelineStageKind.NOTIFY,
                0,
                PipelineStageConfig.notify(CHANNEL, "PIPELINE_RUN_RESULT", Map.of()),
                PipelineRunIf.ON_FAILURE,
                60,
                true,
                1);
    }

    private static PipelineStageSnapshot script(Map<String, String> environment, Map<String, String> secretRefs) {
        return stage(
                "script",
                PipelineStageKind.SCRIPT,
                0,
                PipelineStageConfig.script(SCRIPT, AGENT, Map.of(), secretRefs, environment),
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                1);
    }

    private static PipelineStageSnapshot stage(
            String key,
            PipelineStageKind kind,
            int position,
            PipelineStageConfig config,
            PipelineRunIf runIf,
            int timeout,
            boolean enabled,
            int configVersion) {
        return new PipelineStageSnapshot(
                key, kind, position, configVersion, config, PipelineFailurePolicy.STOP, runIf, timeout, enabled, null);
    }
}

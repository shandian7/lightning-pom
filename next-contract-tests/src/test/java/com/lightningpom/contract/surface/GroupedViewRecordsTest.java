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
package com.lightningpom.contract.surface;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * Grouped view records keep the flat accessor names and their component contract. The Stage-4 deferred
 * version built legacy flat constructors; after the split the records are grouped and live in five service
 * jars, so this continuation freezes the component names Jackson serializes instead.
 */
class GroupedViewRecordsTest {

    @Test
    void groupedView1() {
        assertComponents(
                "com.lightningpom.pipeline.controlplane.pipeline.view.PipelineRunView",
                "identity",
                "lifecycle",
                "definition",
                "queue",
                "lineage",
                "payloads");
    }

    @Test
    void groupedView2() {
        assertComponents(
                "com.lightningpom.pipeline.controlplane.pipeline.view.PipelineStageView",
                "identity",
                "configSnapshot",
                "targetRef",
                "runtimeRefs",
                "failure",
                "cancelInfo",
                "lifecycle",
                "notification",
                "attemptInfo",
                "retryInfo",
                "evaluation",
                "queueInfo");
    }

    @Test
    void groupedView3() {
        assertComponents(
                "com.lightningpom.pipeline.controlplane.pipeline.view.PipelineGraphNodeView",
                "identity",
                "statusInfo",
                "instance",
                "result");
    }

    @Test
    void groupedView4() {
        assertComponents(
                "com.lightningpom.pipeline.controlplane.controller.PipelineSimulationView",
                "ids",
                "plan",
                "report",
                "retention");
    }

    @Test
    void groupedView5() {
        assertComponents(
                "com.lightningpom.pipeline.controlplane.controller.PipelineDefinitionView",
                "identity",
                "limits",
                "content",
                "stages");
    }

    @Test
    void groupedView6() {
        assertComponents(
                "com.lightningpom.pipeline.controlplane.controller.PipelineStageDefinitionView",
                "identity",
                "settings",
                "graph",
                "outputSettings");
    }

    @Test
    void groupedView7() {
        assertComponents(
                "com.lightningpom.pipeline.controlplane.controller.PipelineTemplateStageView",
                "identity",
                "settings",
                "graph",
                "outputSettings");
    }

    @Test
    void groupedView8() {
        assertComponents(
                "com.lightningpom.pipeline.controlplane.controller.ChainEventView",
                "ids",
                "downstreamPipelineName",
                "run",
                "meta");
    }

    @Test
    void groupedView9() {
        assertComponents(
                "com.lightningpom.pipeline.controlplane.controller.GrantView", "identity", "definitions", "meta");
    }

    @Test
    void groupedView10() {
        assertComponents(
                "com.lightningpom.asset.controlplane.controller.ConstantServiceView",
                "identity",
                "launch",
                "runtimeSettings",
                "probe",
                "audit",
                "runtime");
    }

    @Test
    void groupedView11() {
        assertComponents(
                "com.lightningpom.asset.controlplane.controller.ServiceBody", "target", "launch", "policy", "probe");
    }

    @Test
    void groupedView12() {
        assertComponents(
                "com.lightningpom.asset.controlplane.controller.RuntimeView",
                "desiredState",
                "actualState",
                "pid",
                "exitCode",
                "restartCount",
                "lastError",
                "reportedAtEpochMillis",
                "definitionVersion",
                "health",
                "probeError");
    }

    @Test
    void groupedView13() {
        assertComponents(
                "com.lightningpom.gateway.controlplane.controller.OpsView",
                "staleMinutes",
                "summary",
                "agentGroup",
                "transfers",
                "statusFlags");
    }

    @Test
    void groupedView14() {
        assertComponents(
                "com.lightningpom.observability.controlplane.controller.RuleView",
                "identity",
                "policy",
                "audience",
                "audit");
    }

    @Test
    void groupedView15() {
        assertComponents(
                "com.lightningpom.asset.controlplane.controller.CommandRunView",
                "identity",
                "summary",
                "output",
                "proof",
                "timeline");
    }

    @Test
    void groupedView16() {
        assertComponents(
                "com.lightningpom.asset.controlplane.controller.CommandRunView$Transition",
                "sequence",
                "status",
                "atEpochMillis",
                "exitCode",
                "failureReason",
                "stdoutSha256",
                "stdoutBytes",
                "stderrSha256",
                "stderrBytes",
                "truncated",
                "outputIncomplete");
    }

    @Test
    void groupedView17() {
        assertComponents(
                "com.lightningpom.system.controlplane.application.UpgradeJobService$JobView",
                "identity",
                "progress",
                "bundle",
                "audit");
    }

    @Test
    void groupedView18() {
        assertComponents("com.lightningpom.ai.controlplane.ai.ModelView", "identity", "spec", "state");
    }

    @Test
    void groupedView19() {
        assertComponents(
                "com.lightningpom.ai.controlplane.controller.McpServerView", "identity", "auth", "audit", "toolCounts");
    }

    @Test
    void groupedView20() {
        assertComponents(
                "com.lightningpom.ai.controlplane.controller.McpToolView", "identity", "schema", "review", "timing");
    }

    static void assertComponents(String className, String... expected) {
        try {
            Class<?> type = Class.forName(className);
            assertTrue(type.isRecord(), className + " is not a record any more");
            Set<String> names = Arrays.stream(type.getRecordComponents())
                    .map(component -> component.getName())
                    .collect(Collectors.toSet());
            assertEquals(
                    Set.of(expected),
                    names,
                    className + " JSON fields moved; the replay fixtures and the console would see a different shape");
        } catch (ClassNotFoundException missing) {
            throw new AssertionError("the view record moved to another module: " + className, missing);
        }
    }
}

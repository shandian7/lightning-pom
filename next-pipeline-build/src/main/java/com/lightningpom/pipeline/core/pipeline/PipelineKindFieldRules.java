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

import com.lightningpom.core.pipeline.PipelineStageKind;
import java.util.EnumSet;
import java.util.Map;
import java.util.function.Predicate;

/** Per-kind config field allow-list, expressed as groups of config fields each kind must not carry. */
final class PipelineKindFieldRules {

    private enum Group {
        BUILD(PipelineStageChecks::hasBuildConfig),
        SCRIPT_IDENTITY(PipelineStageChecks::hasScriptIdentity),
        SCRIPT_PAYLOAD(PipelineStageChecks::hasScriptPayload),
        SECRET_ENVIRONMENT(PipelineStageChecks::hasSecretEnvironment),
        RELEASE(PipelineStageChecks::hasReleaseConfig),
        NOTIFY(PipelineStageChecks::hasNotifyConfig),
        APPROVAL(PipelineStageChecks::hasApprovalConfig);

        private final Predicate<PipelineStageConfig> present;

        Group(Predicate<PipelineStageConfig> present) {
            this.present = present;
        }
    }

    private static final Map<PipelineStageKind, EnumSet<Group>> FORBIDDEN = Map.ofEntries(
            Map.entry(
                    PipelineStageKind.BUILD,
                    EnumSet.of(
                            Group.SCRIPT_IDENTITY, Group.SCRIPT_PAYLOAD, Group.RELEASE, Group.NOTIFY, Group.APPROVAL)),
            Map.entry(PipelineStageKind.SCRIPT, EnumSet.of(Group.BUILD, Group.RELEASE, Group.NOTIFY, Group.APPROVAL)),
            Map.entry(
                    PipelineStageKind.RELEASE,
                    EnumSet.of(Group.BUILD, Group.SCRIPT_IDENTITY, Group.SCRIPT_PAYLOAD, Group.NOTIFY, Group.APPROVAL)),
            Map.entry(
                    PipelineStageKind.NOTIFY,
                    EnumSet.of(
                            Group.BUILD,
                            Group.SCRIPT_IDENTITY,
                            Group.SECRET_ENVIRONMENT,
                            Group.RELEASE,
                            Group.APPROVAL)),
            Map.entry(
                    PipelineStageKind.PIPELINE,
                    EnumSet.of(
                            Group.BUILD,
                            Group.SCRIPT_IDENTITY,
                            Group.SCRIPT_PAYLOAD,
                            Group.RELEASE,
                            Group.NOTIFY,
                            Group.APPROVAL)),
            Map.entry(
                    PipelineStageKind.APPROVAL,
                    EnumSet.of(Group.BUILD, Group.SCRIPT_IDENTITY, Group.SCRIPT_PAYLOAD, Group.RELEASE, Group.NOTIFY)));
    private static final Map<PipelineStageKind, String> MESSAGES = Map.ofEntries(
            Map.entry(PipelineStageKind.BUILD, "BUILD only accepts buildConfigId"),
            Map.entry(
                    PipelineStageKind.SCRIPT,
                    "SCRIPT only accepts script, agent, variable, secret and environment fields"),
            Map.entry(PipelineStageKind.RELEASE, "RELEASE only accepts upstream, target and script fields"),
            Map.entry(PipelineStageKind.NOTIFY, "NOTIFY only accepts channel, template and variable fields"),
            Map.entry(PipelineStageKind.PIPELINE, "PIPELINE does not accept executor config fields"),
            Map.entry(PipelineStageKind.APPROVAL, "APPROVAL only accepts approver and timeout fields"));

    private PipelineKindFieldRules() {}

    static void validate(PipelineStageKind kind, PipelineStageConfig config) {
        EnumSet<Group> present = presentGroups(config);
        present.retainAll(FORBIDDEN.getOrDefault(kind, EnumSet.noneOf(Group.class)));
        if (!present.isEmpty()) {
            throw new StageRefInvalidException(MESSAGES.get(kind));
        }
        if (kind == PipelineStageKind.SCRIPT || kind == PipelineStageKind.NOTIFY) {
            PipelineStageChecks.validateVariables(config.variables());
        }
    }

    private static EnumSet<Group> presentGroups(PipelineStageConfig config) {
        EnumSet<Group> present = EnumSet.noneOf(Group.class);
        for (Group group : Group.values()) {
            if (group.present.test(config)) {
                present.add(group);
            }
        }
        return present;
    }
}

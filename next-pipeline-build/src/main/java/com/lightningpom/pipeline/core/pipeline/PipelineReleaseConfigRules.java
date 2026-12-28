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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.pipeline.PipelineReleaseTargetConfig;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.pipeline.client.ScriptStore;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** RELEASE stage upstream, target and script reference rules for {@link PipelineStageRules}. */
final class PipelineReleaseConfigRules {

    private final ScriptStore scripts;
    private final AgentStore agents;

    PipelineReleaseConfigRules(ScriptStore scripts, AgentStore agents) {
        this.scripts = scripts;
        this.agents = agents;
    }

    void validate(
            TenantId tenant,
            PipelineStageSnapshot stage,
            PipelineStageConfig config,
            Map<String, PipelineStageSnapshot> prior) {
        List<String> upstreams = config.upstreams();
        if (stage.configVersion() == 1) {
            requireV1Upstreams(config, upstreams);
        } else {
            requireV2Upstreams(config, upstreams);
        }
        requireBuildUpstreams(upstreams, prior);
        requireTargets(tenant, stage.configVersion(), config, upstreams);
        requireScripts(tenant, config);
    }

    private static void requireV1Upstreams(PipelineStageConfig config, List<String> upstreams) {
        if (config.upstreamStageKey() == null || !config.upstreamStageKeys().isEmpty() || upstreams.size() != 1) {
            throw new StageRefInvalidException("RELEASE v1 needs exactly one upstreamStageKey");
        }
    }

    private static void requireV2Upstreams(PipelineStageConfig config, List<String> upstreams) {
        if (upstreams.isEmpty()
                || upstreams.size() > 4
                || new HashSet<>(upstreams).size() != upstreams.size()
                || !upstreamKeyAgrees(config, upstreams)) {
            throw new StageRefInvalidException("RELEASE v2 needs 1 to 4 distinct upstreamStageKeys");
        }
    }

    private static boolean upstreamKeyAgrees(PipelineStageConfig config, List<String> upstreams) {
        return config.upstreamStageKey() == null || config.upstreamStageKey().equals(upstreams.getFirst());
    }

    private static void requireBuildUpstreams(List<String> upstreams, Map<String, PipelineStageSnapshot> prior) {
        for (String upstreamKey : upstreams) {
            PipelineStageSnapshot upstream = prior.get(upstreamKey);
            if (upstream == null || upstream.kind() != PipelineStageKind.BUILD) {
                throw new StageRefInvalidException("RELEASE must name earlier BUILD stages");
            }
        }
    }

    private void requireTargets(TenantId tenant, int version, PipelineStageConfig config, List<String> upstreams) {
        List<PipelineReleaseTargetConfig> targets = config.targets();
        if (targets == null || targets.isEmpty() || targets.size() > 100) {
            throw new StageRefInvalidException("RELEASE needs 1 to 100 targets");
        }
        Set<String> seen = new HashSet<>();
        for (PipelineReleaseTargetConfig target : targets) {
            checkTarget(tenant, version, target, upstreams, seen);
        }
        for (String upstreamKey : upstreams) {
            requireUpstreamCovered(config, upstreams, upstreamKey);
        }
    }

    private void checkTarget(
            TenantId tenant,
            int version,
            PipelineReleaseTargetConfig target,
            List<String> upstreams,
            Set<String> seen) {
        if (version == 1 && target.upstreamStageKey() != null) {
            throw new StageRefInvalidException("RELEASE v1 targets cannot override upstreamStageKey");
        }
        String upstreamKey = effectiveUpstream(target, upstreams);
        if (upstreamKey == null || !upstreams.contains(upstreamKey)) {
            throw new StageRefInvalidException("release target must name one of the upstream BUILD stages");
        }
        StageAgentReference.require(agents, tenant, target.agentId());
        requireTargetPath(target);
        if (!seen.add(
                upstreamKey + "\u0000" + target.agentId() + "\u0000" + target.rootId() + "\u0000" + target.path())) {
            throw new StageRefInvalidException("release target is named twice");
        }
    }

    private static String effectiveUpstream(PipelineReleaseTargetConfig target, List<String> upstreams) {
        if (target.upstreamStageKey() != null) {
            return target.upstreamStageKey();
        }
        return upstreams.size() == 1 ? upstreams.getFirst() : null;
    }

    private static void requireUpstreamCovered(PipelineStageConfig config, List<String> upstreams, String upstreamKey) {
        boolean hasTarget =
                config.targets().stream().anyMatch(target -> upstreamKey.equals(effectiveUpstream(target, upstreams)));
        if (!hasTarget) {
            throw new StageRefInvalidException("each release upstream needs at least one target");
        }
    }

    private static void requireTargetPath(PipelineReleaseTargetConfig target) {
        if (target.rootId() == null || target.rootId().isBlank() || !targetPathClean(target.path())) {
            throw new StageRefInvalidException("release target path must stay inside its root");
        }
    }

    private static boolean targetPathClean(String path) {
        return path != null && !path.isBlank() && !path.startsWith("/") && !path.contains("..");
    }

    private void requireScripts(TenantId tenant, PipelineStageConfig config) {
        if (config.preScriptId() != null
                && scripts.find(tenant, config.preScriptId()).isEmpty()) {
            throw new StageRefInvalidException("RELEASE preScriptId is missing");
        }
        if (config.postScriptId() != null
                && scripts.find(tenant, config.postScriptId()).isEmpty()) {
            throw new StageRefInvalidException("RELEASE postScriptId is missing");
        }
    }
}

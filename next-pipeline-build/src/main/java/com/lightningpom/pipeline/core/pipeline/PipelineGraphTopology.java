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

import com.lightningpom.core.pipeline.PipelineDependency;
import com.lightningpom.core.pipeline.PipelineLimitExceededException;
import com.lightningpom.core.pipeline.PipelineStageKind;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.regex.Pattern;

/** Indexes stages and validates the dependency graph shape of a v2 definition. */
final class PipelineGraphTopology {

    private static final Pattern STAGE_KEY = Pattern.compile("[a-z][a-z0-9_-]{0,63}");

    private PipelineGraphTopology() {}

    static Map<String, PipelineDraft.Stage> indexStages(List<PipelineDraft.Stage> stages) {
        Map<String, PipelineDraft.Stage> byKey = new LinkedHashMap<>();
        Set<Integer> positions = new HashSet<>();
        for (PipelineDraft.Stage stage : stages) {
            validateStageEntry(stage, byKey, positions);
            byKey.put(stage.stageKey(), stage);
        }
        return Map.copyOf(byKey);
    }

    private static void validateStageEntry(
            PipelineDraft.Stage stage, Map<String, PipelineDraft.Stage> byKey, Set<Integer> positions) {
        if (stage == null
                || stage.stageKey() == null
                || !STAGE_KEY.matcher(stage.stageKey()).matches()
                || byKey.containsKey(stage.stageKey())) {
            throw new PipelineGraphInvalidException("stageKey must be unique and match [a-z][a-z0-9_-]{0,63}");
        }
        if (!positions.add(stage.positionIndex())) {
            throw new PipelineGraphInvalidException("positionIndex must be unique");
        }
        validateStageContent(stage);
    }

    private static void validateStageContent(PipelineDraft.Stage stage) {
        if (stage.kind() == null || stage.config() == null || stage.configJson() == null) {
            throw new PipelineGraphInvalidException("every stage needs kind, config and configJson");
        }
        if (stage.configJson().getBytes(StandardCharsets.UTF_8).length > PipelineValidator.MAX_CONFIG_BYTES) {
            throw new PipelineLimitExceededException("stage config_json exceeds 16 KiB");
        }
        if (stage.parallelGroup() != null && !stage.parallelGroup().isBlank()) {
            throw new PipelineGraphInvalidException("v2 stages cannot declare parallelGroup");
        }
        if (!PipelineGraphLimits.FAILURE_POLICIES.contains(stage.failurePolicy())) {
            throw new PipelineGraphInvalidException("v2 stage failurePolicy is invalid");
        }
    }

    static void validateEdges(Map<String, PipelineDraft.Stage> byKey) {
        int total = 0;
        for (PipelineDraft.Stage stage : byKey.values()) {
            if (stage.dependsOn().size() > PipelineGraphValidator.MAX_DEPENDENCIES) {
                throw new PipelineLimitExceededException("a stage has at most 32 dependencies");
            }
            total += validateStageEdges(stage, byKey);
        }
        if (total > PipelineGraphValidator.MAX_EDGES) {
            throw new PipelineLimitExceededException(
                    "a v2 pipeline has at most " + PipelineGraphValidator.MAX_EDGES + " dependency edges");
        }
    }

    private static int validateStageEdges(PipelineDraft.Stage stage, Map<String, PipelineDraft.Stage> byKey) {
        Set<String> seen = new HashSet<>();
        int total = 0;
        for (PipelineDependency dependency : stage.dependsOn()) {
            total++;
            if (dependency == null
                    || dependency.stageKey() == null
                    || dependency.stageKey().equals(stage.stageKey())
                    || !seen.add(dependency.stageKey())) {
                throw new PipelineGraphInvalidException("dependency edges must be distinct and cannot self-reference");
            }
            PipelineDraft.Stage upstream = byKey.get(dependency.stageKey());
            if (upstream == null) {
                throw new PipelineGraphInvalidException(
                        "dependency references a missing stage: " + dependency.stageKey());
            }
            if (!upstream.enabled()) {
                throw new PipelineGraphInvalidException(
                        "dependency references a disabled stage: " + dependency.stageKey());
            }
        }
        return total;
    }

    static List<String> topologicalOrder(Map<String, PipelineDraft.Stage> byKey) {
        Map<String, Integer> indegree = new HashMap<>();
        Map<String, List<String>> dependents = new HashMap<>();
        for (PipelineDraft.Stage stage : byKey.values()) {
            indegree.put(stage.stageKey(), stage.dependsOn().size());
            for (PipelineDependency dependency : stage.dependsOn()) {
                dependents
                        .computeIfAbsent(dependency.stageKey(), _ -> new ArrayList<>())
                        .add(stage.stageKey());
            }
        }
        PriorityQueue<PipelineDraft.Stage> ready =
                new PriorityQueue<>(Comparator.comparingInt(PipelineDraft.Stage::positionIndex)
                        .thenComparing(PipelineDraft.Stage::stageKey));
        byKey.values().stream()
                .filter(stage -> indegree.get(stage.stageKey()) == 0)
                .forEach(ready::add);
        List<String> ordered = new ArrayList<>();
        while (!ready.isEmpty()) {
            PipelineDraft.Stage stage = ready.remove();
            ordered.add(stage.stageKey());
            for (String dependent : dependents.getOrDefault(stage.stageKey(), List.of())) {
                int remaining = indegree.merge(dependent, -1, Integer::sum);
                if (remaining == 0) {
                    ready.add(byKey.get(dependent));
                }
            }
        }
        if (ordered.size() != byKey.size()) {
            throw new PipelineGraphInvalidException("pipeline dependency graph contains a cycle");
        }
        return List.copyOf(ordered);
    }

    static Map<String, Set<String>> ancestors(Map<String, PipelineDraft.Stage> byKey, List<String> topological) {
        Map<String, Set<String>> ancestors = new HashMap<>();
        for (String key : topological) {
            Set<String> upstream = new LinkedHashSet<>();
            for (PipelineDependency dependency : byKey.get(key).dependsOn()) {
                upstream.add(dependency.stageKey());
                upstream.addAll(ancestors.get(dependency.stageKey()));
            }
            ancestors.put(key, Set.copyOf(upstream));
        }
        return Map.copyOf(ancestors);
    }

    static void validateRootsAndReachability(Map<String, PipelineDraft.Stage> byKey) {
        List<PipelineDraft.Stage> roots = byKey.values().stream()
                .filter(stage -> stage.enabled()
                        && stage.runIf() == PipelineRunIf.ON_SUCCESS
                        && stage.dependsOn().isEmpty())
                .toList();
        if (roots.isEmpty()) {
            throw new PipelineGraphInvalidException("a v2 pipeline needs an enabled root stage");
        }
        Map<String, List<String>> dependents = dependents(byKey);
        Set<String> reachable = reachableFrom(roots, byKey, dependents);
        for (PipelineDraft.Stage stage : byKey.values()) {
            if (isOrdinaryEnabled(stage) && !reachable.contains(stage.stageKey())) {
                throw new PipelineGraphInvalidException(
                        "stage is unreachable from an enabled root: " + stage.stageKey());
            }
        }
    }

    private static Map<String, List<String>> dependents(Map<String, PipelineDraft.Stage> byKey) {
        Map<String, List<String>> dependents = new HashMap<>();
        for (PipelineDraft.Stage stage : byKey.values()) {
            for (PipelineDependency dependency : stage.dependsOn()) {
                dependents
                        .computeIfAbsent(dependency.stageKey(), _ -> new ArrayList<>())
                        .add(stage.stageKey());
            }
        }
        return dependents;
    }

    private static Set<String> reachableFrom(
            List<PipelineDraft.Stage> roots,
            Map<String, PipelineDraft.Stage> byKey,
            Map<String, List<String>> dependents) {
        Set<String> reachable = new HashSet<>();
        Deque<String> pending = new ArrayDeque<>();
        roots.forEach(stage -> pending.add(stage.stageKey()));
        while (!pending.isEmpty()) {
            String key = pending.remove();
            PipelineDraft.Stage stage = byKey.get(key);
            if (!reachable.add(key) || !isOrdinaryEnabled(stage)) {
                continue;
            }
            pending.addAll(dependents.getOrDefault(key, List.of()));
        }
        return reachable;
    }

    private static boolean isOrdinaryEnabled(PipelineDraft.Stage stage) {
        return stage.enabled() && stage.runIf() == PipelineRunIf.ON_SUCCESS;
    }

    static void validateFinalizers(Map<String, PipelineDraft.Stage> byKey) {
        int lastNonFinalizer = byKey.values().stream()
                .filter(stage -> stage.runIf() == PipelineRunIf.ON_SUCCESS)
                .mapToInt(PipelineDraft.Stage::positionIndex)
                .max()
                .orElse(-1);
        for (PipelineDraft.Stage stage : byKey.values()) {
            if (stage.runIf() != PipelineRunIf.ON_SUCCESS) {
                validateFinalizer(stage, lastNonFinalizer);
            }
        }
        validateNoFinalizerDependency(byKey);
    }

    private static void validateFinalizer(PipelineDraft.Stage stage, int lastNonFinalizer) {
        boolean allowedKind = Set.of(PipelineStageKind.SCRIPT, PipelineStageKind.NOTIFY, PipelineStageKind.PIPELINE)
                .contains(stage.kind());
        if (!allowedKind || stage.positionIndex() <= lastNonFinalizer) {
            throw new PipelineGraphInvalidException("finalizer kind or position are invalid");
        }
        if (stage.dependsOn().size() > 1 && !stage.orchestration().join().declared()) {
            throw new PipelineGraphInvalidException(
                    "a finalizer with multiple dependencies must declare an explicit join");
        }
    }

    private static void validateNoFinalizerDependency(Map<String, PipelineDraft.Stage> byKey) {
        for (PipelineDraft.Stage stage : byKey.values()) {
            for (PipelineDependency dependency : stage.dependsOn()) {
                if (byKey.get(dependency.stageKey()).runIf() != PipelineRunIf.ON_SUCCESS) {
                    throw new PipelineGraphInvalidException("a finalizer cannot be used as a dependency");
                }
            }
        }
    }
}

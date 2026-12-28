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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.build.CronSchedule;
import com.lightningpom.core.pipeline.PipelineDependency;
import com.lightningpom.core.pipeline.PipelineStageKind;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Deterministic, seeded property-based / fuzz tests for the pipeline's three pure front doors:
 * the expression compiler/evaluator, the cron parser, and the graph topology. No extra test
 * framework is needed: each property generates many bounded cases from a fixed seed, so a failure
 * reproduces on any machine and in any order.
 *
 * <p>The properties check invariants rather than individual examples: well-formed inputs preserve
 * their meaning through compile/evaluate or parse/nextAfter; arbitrary byte soup is rejected by the
 * declared exception type instead of escaping as an unexpected runtime failure; a generated DAG
 * always admits a topological order in which every dependency precedes its dependent, and a
 * back-edge always breaks it.
 */
class PipelinePropertyFuzzTest {

    private static final int CASES = 150;
    private static final int CRON_CASES = 40;
    private static final long SEED = 0x4C50_4854_2026_1228L;
    private static final PipelineExpressionScope EMPTY_SCOPE = new PipelineExpressionScope(null, null, false, false);
    private static final Instant BASE = Instant.parse("2026-12-28T12:00:00Z");

    @Test
    void arithmeticExpressionsEvaluateToTheirGeneratedValue() {
        Random random = new Random(SEED);
        for (int i = 0; i < CASES; i++) {
            int left = random.nextInt(1000);
            int right = random.nextInt(1000);
            String operator = switch (random.nextInt(3)) {
                case 0 -> "+";
                case 1 -> "-";
                default -> "*";
            };
            int expected = switch (operator) {
                case "+" -> left + right;
                case "-" -> left - right;
                default -> left * right;
            };
            String source = left + " " + operator + " " + right;
            PipelineCompiledExpression compiled = PipelineExpressionCompiler.compile(source, EMPTY_SCOPE);
            Object evaluated = PipelineExpressionEvaluator.evaluate(compiled, Map.of(), Duration.ofSeconds(1));
            assertEquals((double) expected, ((Number) evaluated).doubleValue(), 1e-9, "expression " + source);
        }
    }

    @Test
    void arbitraryExpressionTextOnlyFailsWithTheDeclaredInvalidException() {
        Random random = new Random(SEED + 1);
        String alphabet = "0123456789abcdef +-*/()[]{}.,:'\"!<>=&|a";
        for (int i = 0; i < CASES * 2; i++) {
            int length = 1 + random.nextInt(120);
            StringBuilder source = new StringBuilder(length);
            for (int c = 0; c < length; c++) {
                source.append(alphabet.charAt(random.nextInt(alphabet.length())));
            }
            try {
                PipelineCompiledExpression compiled =
                        PipelineExpressionCompiler.compile(source.toString(), EMPTY_SCOPE);
                assertNotNull(compiled.type(), "expression " + source);
                Object value = PipelineExpressionEvaluator.evaluate(compiled, Map.of(), Duration.ofSeconds(1));
                assertTrue(
                        value instanceof Boolean
                                || value instanceof Number
                                || value instanceof String
                                || value instanceof List<?>
                                || value instanceof Map<?, ?>,
                        "unexpected evaluated type for " + source);
            } catch (PipelineConditionInvalidException expected) {
                assertNotNull(expected.getMessage());
            }
        }
    }

    @Test
    void cronOccurrencesAreStrictlyIncreasingAndIdempotent() {
        Random random = new Random(SEED + 2);
        for (int i = 0; i < CRON_CASES; i++) {
            String expression = random.nextBoolean() ? "* * * * *" : randomCron(random);
            CronSchedule schedule = CronSchedule.parse(expression);
            Instant after = BASE.plusSeconds(random.nextInt(3600) * 60L);
            Instant first = schedule.nextAfter(after, ZoneOffset.UTC);
            assertTrue(
                    first.isAfter(after), "cron " + expression + " must return an occurrence strictly after " + after);
            Instant again = schedule.nextAfter(first.minusSeconds(1), ZoneOffset.UTC);
            assertEquals(
                    first,
                    again,
                    "cron " + expression + " must return the first occurrence after any instant just before it");
            assertTrue(schedule.nextAfter(first, ZoneOffset.UTC).isAfter(first));
        }
    }

    @Test
    void malformedCronOnlyFailsWithIllegalArgument() {
        Random random = new Random(SEED + 3);
        String alphabet = "0123456789*/, -abc";
        for (int i = 0; i < CASES; i++) {
            int length = random.nextInt(40);
            StringBuilder source = new StringBuilder(length);
            for (int c = 0; c < length; c++) {
                source.append(alphabet.charAt(random.nextInt(alphabet.length())));
            }
            try {
                CronSchedule.parse(source.toString());
            } catch (IllegalArgumentException expected) {
                assertNotNull(expected.getMessage());
            }
        }
    }

    @Test
    void generatedDagsAlwaysHaveAValidTopologicalOrderAndTransitiveAncestors() {
        Random random = new Random(SEED + 4);
        for (int i = 0; i < CASES; i++) {
            int count = 2 + random.nextInt(16);
            Map<String, PipelineDraft.Stage> byKey = new LinkedHashMap<>();
            for (int index = 0; index < count; index++) {
                String key = "stage-" + index;
                List<PipelineDependency> deps = new ArrayList<>();
                for (int earlier = 0; earlier < index; earlier++) {
                    if (random.nextInt(4) == 0) {
                        deps.add(new PipelineDependency("stage-" + earlier, "SUCCESS"));
                    }
                }
                byKey.put(key, stage(key, index, deps));
            }
            assertValidTopologicalOrderAndAncestors(byKey);
        }
    }

    static void assertValidTopologicalOrderAndAncestors(Map<String, PipelineDraft.Stage> byKey) {
        int count = byKey.size();
        PipelineGraphTopology.validateEdges(byKey);
        List<String> order = PipelineGraphTopology.topologicalOrder(byKey);
        assertEquals(count, order.size());
        assertEquals(new HashSet<>(byKey.keySet()), new HashSet<>(order));
        Map<String, Integer> position = new HashMap<>();
        for (int index = 0; index < order.size(); index++) {
            position.put(order.get(index), index);
        }
        Map<String, Set<String>> ancestors = PipelineGraphTopology.ancestors(byKey, order);
        for (PipelineDraft.Stage stage : byKey.values()) {
            Set<String> expected = new HashSet<>();
            for (PipelineDependency dep : stage.dependsOn()) {
                assertTrue(
                        position.get(dep.stageKey()) < position.get(stage.stageKey()),
                        "dependency " + dep.stageKey() + " must precede " + stage.stageKey());
                expected.add(dep.stageKey());
                expected.addAll(ancestors.get(dep.stageKey()));
            }
            assertEquals(expected, ancestors.get(stage.stageKey()), "ancestors of " + stage.stageKey());
        }
    }

    @Test
    void cyclesAndInvalidEdgesAreAlwaysRejected() {
        Random random = new Random(SEED + 5);
        for (int i = 0; i < CASES; i++) {
            int count = 3 + random.nextInt(8);
            Map<String, PipelineDraft.Stage> byKey = new LinkedHashMap<>();
            for (int index = 0; index < count; index++) {
                byKey.put("stage-" + index, stage("stage-" + index, index, List.of()));
            }
            int from = random.nextInt(count);
            int to = random.nextInt(count);
            // Two opposed edges (or one self-edge when from == to) always create a cycle.
            byKey.put(
                    "stage-" + from,
                    stage("stage-" + from, from, List.of(new PipelineDependency("stage-" + to, "SUCCESS"))));
            byKey.put(
                    "stage-" + to,
                    stage("stage-" + to, to, List.of(new PipelineDependency("stage-" + from, "SUCCESS"))));
            assertThrows(PipelineGraphInvalidException.class, () -> PipelineGraphTopology.topologicalOrder(byKey));
            assertFalse(byKey.isEmpty());
        }
    }

    static PipelineDraft.Stage stage(String key, int index, List<PipelineDependency> deps) {
        return new PipelineDraft.Stage(
                key,
                PipelineStageKind.SCRIPT,
                index,
                2,
                null,
                null,
                null,
                null,
                60,
                true,
                null,
                deps,
                PipelineStageOrchestration.empty());
    }

    static String randomCron(Random random) {
        return field(random, 0, 59) + " " + field(random, 0, 23) + " " + field(random, 1, 28) + " "
                + field(random, 1, 12) + " " + field(random, 0, 6);
    }

    static String field(Random random, int min, int max) {
        int choice = random.nextInt(8);
        return switch (choice) {
            case 0, 1, 2, 3 -> "*";
            case 4 -> String.valueOf(min + random.nextInt(max - min + 1));
            case 5, 6 -> {
                int a = min + random.nextInt(max - min + 1);
                int b = a + random.nextInt(max - a + 1);
                yield a + "-" + b;
            }
            default -> {
                int a = min + random.nextInt(max - min + 1);
                int b = min + random.nextInt(max - min + 1);
                yield a + "," + b;
            }
        };
    }
}

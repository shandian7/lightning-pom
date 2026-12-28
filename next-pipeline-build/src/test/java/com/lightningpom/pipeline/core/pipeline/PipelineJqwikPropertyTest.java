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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.build.CronSchedule;
import com.lightningpom.core.pipeline.PipelineDependency;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.constraints.IntRange;
import org.junit.jupiter.api.Test;

/**
 * Jqwik property-based tests for the expression, cron and graph-topology front doors. Random seeds
 * are themselves generated inputs so jqwik can shrink a failing seed to a minimal counterexample.
 */
class PipelineJqwikPropertyTest {

    private static final PipelineExpressionScope EMPTY_SCOPE = new PipelineExpressionScope(null, null, false, false);
    private static final Instant BASE = Instant.parse("2026-12-28T12:00:00Z");
    private static final String EXPR_ALPHABET = "0123456789abcdef +-*/()[]{}.,:'\"!<>=&|a";
    private static final String CRON_ALPHABET = "0123456789*/, -abc";

    @Test
    void expressionAndCronSmoke() {
        assertEquals(
                4,
                CronSchedule.parse("0 4 * * *")
                        .nextAfter(BASE, ZoneOffset.UTC)
                        .atZone(ZoneOffset.UTC)
                        .getHour());
        assertNotNull(EMPTY_SCOPE);
    }

    @Property(tries = 200)
    void arithmeticExpressionsEvaluateToTheirGeneratedValue(
            @ForAll @IntRange(min = -10_000, max = 10_000) int left,
            @ForAll @IntRange(min = -10_000, max = 10_000) int right,
            @ForAll("operators") String operator) {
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

    @Property(tries = 300)
    void arbitraryExpressionTextOnlyFailsWithDeclaredException(@ForAll("expressionSoup") String source) {
        try {
            PipelineCompiledExpression compiled = PipelineExpressionCompiler.compile(source, EMPTY_SCOPE);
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

    @Property(tries = 100)
    void cronOccurrencesAreStrictlyIncreasingAndIdempotent(
            @ForAll long seed, @ForAll @IntRange(min = 0, max = 3600) int offsetMinutes) {
        String expression = new Random(seed).nextBoolean()
                ? "* * * * *"
                : PipelinePropertyFuzzTest.randomCron(new Random(seed + 1));
        CronSchedule schedule = CronSchedule.parse(expression);
        Instant after = BASE.plusSeconds(offsetMinutes * 60L);
        Instant first = schedule.nextAfter(after, ZoneOffset.UTC);
        assertTrue(first.isAfter(after), "cron " + expression + " after " + after);
        assertEquals(first, schedule.nextAfter(first.minusSeconds(1), ZoneOffset.UTC));
        assertTrue(schedule.nextAfter(first, ZoneOffset.UTC).isAfter(first));
    }

    @Property(tries = 200)
    void malformedCronOnlyFailsWithIllegalArgument(@ForAll("cronSoup") String source) {
        try {
            CronSchedule.parse(source);
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
    }

    @Property(tries = 150)
    void generatedDagsAlwaysHaveValidTopologicalOrderAndTransitiveAncestors(
            @ForAll @IntRange(min = 2, max = 16) int count, @ForAll long seed) {
        Map<String, PipelineDraft.Stage> byKey = java.util.stream.IntStream.range(0, count)
                .boxed()
                .collect(
                        LinkedHashMap::new,
                        (map, index) -> map.put(
                                "stage-" + index,
                                PipelinePropertyFuzzTest.stage(
                                        "stage-" + index,
                                        index,
                                        java.util.stream.IntStream.range(0, index)
                                                .filter(earlier ->
                                                        (earlier * 31L + Math.floorMod(seed, 97L)) % 4L == 0L)
                                                .mapToObj(earlier ->
                                                        new PipelineDependency("stage-" + earlier, "SUCCESS"))
                                                .toList())),
                        Map::putAll);
        PipelinePropertyFuzzTest.assertValidTopologicalOrderAndAncestors(byKey);
    }

    @Property(tries = 150)
    void cyclesAreAlwaysRejected(@ForAll @IntRange(min = 3, max = 12) int count, @ForAll long seed) {
        Random random = new Random(seed);
        Map<String, PipelineDraft.Stage> byKey = new LinkedHashMap<>();
        for (int index = 0; index < count; index++) {
            byKey.put("stage-" + index, PipelinePropertyFuzzTest.stage("stage-" + index, index, List.of()));
        }
        int from = random.nextInt(count);
        int to = random.nextInt(count);
        byKey.put(
                "stage-" + from,
                PipelinePropertyFuzzTest.stage(
                        "stage-" + from, from, List.of(new PipelineDependency("stage-" + to, "SUCCESS"))));
        byKey.put(
                "stage-" + to,
                PipelinePropertyFuzzTest.stage(
                        "stage-" + to, to, List.of(new PipelineDependency("stage-" + from, "SUCCESS"))));
        assertThrows(PipelineGraphInvalidException.class, () -> PipelineGraphTopology.topologicalOrder(byKey));
    }

    @Provide
    Arbitrary<String> operators() {
        return Arbitraries.of("+", "-", "*");
    }

    @Provide
    Arbitrary<String> expressionSoup() {
        return charsFrom(EXPR_ALPHABET, 120);
    }

    @Provide
    Arbitrary<String> cronSoup() {
        return charsFrom(CRON_ALPHABET, 40);
    }

    private static Arbitrary<String> charsFrom(String alphabet, int maxLength) {
        return Arbitraries.integers()
                .between(0, alphabet.length() - 1)
                .map(index -> String.valueOf(alphabet.charAt(index)))
                .list()
                .ofMinSize(1)
                .ofMaxSize(maxLength)
                .map(chars -> String.join("", chars));
    }
}

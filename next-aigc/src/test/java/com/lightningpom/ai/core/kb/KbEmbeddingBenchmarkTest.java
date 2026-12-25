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
package com.lightningpom.ai.core.kb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The 1k / 10k retrieval baseline. It measures the in-process ranker every non-PostgreSQL dialect uses and the
 * hybrid merge's vector half; PostgreSQL's pgvector path is measured by the real-engine suite. The assertion is a
 * generous ceiling, not a performance promise: a regression that turns a linear scan into something quadratic fails.
 */
class KbEmbeddingBenchmarkTest {

    private static final KbHashingEmbedder EMBEDDER = new KbHashingEmbedder();

    @Test
    void ranksTenThousandChunksWithinTheLinearScanBudget() {
        for (int size : List.of(1_000, 10_000)) {
            List<KbChunk> chunks = synthetic(size);
            float[] query = EMBEDDER.embed(TenantId.STANDALONE, "backup disk full permission");
            // The ranked path production now uses: precomputed query norm + bounded top-K heap.
            List<KbHit> hits = KbEmbedding.rankTopK(query, chunks, 10);
            assertTrue(hits.size() == 10);

            // Equivalence guard: the optimized path must return the same hits, in the same order, with the
            // same bits as the cosine-and-full-sort path it replaced. Compare first, then time only the
            // path under test so the guard's work is not counted in the number the acceptance record quotes.
            List<KbHit> reference = chunks.stream()
                    .map(chunk -> new KbHit(chunk, KbEmbedding.cosine(query, chunk.embedding())))
                    .sorted(Comparator.comparingDouble(KbHit::score).reversed())
                    .limit(10)
                    .toList();
            for (int i = 0; i < 10; i++) {
                assertTrue(
                        hits.get(i).chunk().id().equals(reference.get(i).chunk().id()));
                assertTrue(Double.doubleToLongBits(hits.get(i).score())
                        == Double.doubleToLongBits(reference.get(i).score()));
            }

            // Warm up, then take the median of several runs: a single nanoTime reading on a shared runner is
            // too noisy to be a performance instrument. C2 has compiled the ranker by the fifth iteration.
            for (int i = 0; i < 5; i++) {
                KbEmbedding.rankTopK(query, chunks, 10);
            }
            long[] samples = new long[7];
            for (int i = 0; i < samples.length; i++) {
                long started = System.nanoTime();
                KbEmbedding.rankTopK(query, chunks, 10);
                samples[i] = (System.nanoTime() - started) / 1_000_000;
            }
            java.util.Arrays.sort(samples);
            long millis = samples[samples.length / 2];
            System.out.println("[kb-bench] chunks=" + size + " topK=10 vectorScanMillis=" + millis);
            assertTrue(millis < 2_000, "a " + size + "-chunk scan took " + millis + " ms");
        }
    }

    @Test
    void keepsInputOrderWhenScoresTie() {
        float[] query = new float[KbEmbedding.DIMENSIONS];
        query[0] = 1;
        List<KbChunk> chunks = List.of(
                chunk("zero-first", new float[KbEmbedding.DIMENSIONS]),
                chunk("zero-second", new float[KbEmbedding.DIMENSIONS]),
                chunk("match", query.clone()));

        List<KbHit> ranked = KbEmbedding.rankTopK(query, chunks, 2);
        List<KbHit> reference = chunks.stream()
                .map(chunk -> new KbHit(chunk, KbEmbedding.cosine(query, chunk.embedding())))
                .sorted(Comparator.comparingDouble(KbHit::score).reversed())
                .limit(2)
                .toList();

        assertEquals(
                reference.stream().map(hit -> hit.chunk().id()).toList(),
                ranked.stream().map(hit -> hit.chunk().id()).toList());
        for (int i = 0; i < ranked.size(); i++) {
            assertEquals(
                    Double.doubleToLongBits(reference.get(i).score()),
                    Double.doubleToLongBits(ranked.get(i).score()));
        }
    }

    @Test
    void refusesVectorsWithADifferentDimension() {
        float[] query = new float[KbEmbedding.DIMENSIONS];
        query[0] = 1;

        assertEquals(
                assertThrows(IllegalArgumentException.class, () -> KbEmbedding.cosine(query, new float[] {1}))
                        .getMessage(),
                assertThrows(
                                IllegalArgumentException.class,
                                () -> KbEmbedding.rankTopK(query, List.of(chunk("short", new float[] {1})), 1))
                        .getMessage());
        assertThrows(
                IllegalArgumentException.class,
                () -> KbEmbedding.rankTopK(query, List.of(chunk("long", new float[KbEmbedding.DIMENSIONS + 1])), 1));
    }

    private static KbChunk chunk(String content, float[] embedding) {
        return new KbChunk(
                TenantId.STANDALONE,
                UUID.nameUUIDFromBytes(content.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                UUID.fromString("00000000-0000-0000-0000-000000000001"),
                UUID.fromString("00000000-0000-0000-0000-000000000002"),
                "synthetic",
                KbSourceType.SOP,
                0,
                "heading",
                content,
                embedding,
                1,
                null);
    }

    private static List<KbChunk> synthetic(int size) {
        Random random = new Random(42);
        String[] words = {
            "backup", "disk", "permission", "pipeline", "agent", "service", "docker", "network", "restore", "ticket"
        };
        List<KbChunk> chunks = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            StringBuilder text = new StringBuilder();
            for (int w = 0; w < 24; w++) {
                text.append(words[random.nextInt(words.length)]).append(' ');
            }
            chunks.add(new KbChunk(
                    null,
                    java.util.UUID.randomUUID(),
                    java.util.UUID.fromString("00000000-0000-0000-0000-000000000001"),
                    java.util.UUID.randomUUID(),
                    "synthetic",
                    KbSourceType.SOP,
                    i,
                    "heading",
                    text.toString(),
                    EMBEDDER.embed(TenantId.STANDALONE, text.toString()),
                    24,
                    null));
        }
        return chunks;
    }
}

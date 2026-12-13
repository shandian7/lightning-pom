package com.lightningpom.core.kb;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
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

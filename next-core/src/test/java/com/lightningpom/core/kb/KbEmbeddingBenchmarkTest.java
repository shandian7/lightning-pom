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
            long started = System.nanoTime();
            List<KbHit> hits = chunks.stream()
                    .map(chunk -> new KbHit(chunk, KbEmbedding.cosine(query, chunk.embedding())))
                    .sorted(Comparator.comparingDouble(KbHit::score).reversed())
                    .limit(10)
                    .toList();
            long millis = (System.nanoTime() - started) / 1_000_000;
            System.out.println("[kb-bench] chunks=" + size + " topK=10 vectorScanMillis=" + millis);
            assertTrue(hits.size() == 10);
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

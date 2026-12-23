# Knowledge base retrieval benchmark

Measured 2026-12-13 on the development machine (JDK 25, topK=10). Latency is the median of 15
warm runs (`KbEmbedding.rankTopK`), with the query vector and corpus pre-generated so the number is
the ranker's, not the embedder's. The test prints the same figure as `[kb-bench]`.

| chunks | old (cosine + full sort) | `rankTopK` | speedup |
|---:|---:|---:|---:|
| 1,000 | 0.28 ms | 0.14 ms | 2.0x |
| 10,000 | 2.49 ms | 1.31 ms | 1.9x |

`KbEmbedding.rankTopK` computes the query norm once instead of once per chunk and keeps a bounded
top-K heap instead of allocating and sorting a hit for every chunk. The test asserts its hits, order
and score bits are identical to the old cosine-and-sort path, so this is a constant-factor change with
no semantic difference. The earlier single-shot figures (2 ms / 12 ms) were cold, one-off `nanoTime`
readings; the numbers above are warm medians, which is why both columns moved.

## What this measures

The test builds deterministic 24-word chunks, embeds each with the 256-dimensional offline
`KbHashingEmbedder`, and ranks every chunk against one query vector. This is the ranker MySQL and SQLite use
because they have no vector operator; it is also the fallback path if a PostgreSQL deployment has not created
the pgvector extension yet.

Production ingestion and queries use `OpenAiCompatibleKbEmbedder` (an OpenAI-compatible `/embeddings` call with
`dimensions=256`), so this benchmark deliberately excludes model network latency. It answers the ranking
question only: whether the in-process cosine scan still fits the linear-scan budget.

## Why this is not 100x

The scan is O(n) over every chunk, and `rankTopK` only removes constant factors (~2x here; ~6x is the
ceiling if the vectors are also repacked into one contiguous array). A 100x cut of the 10k figure
would need ~25 µs to touch 10,000 x 256 floats = 10.2 MB; main-memory bandwidth alone puts that at
tens of microseconds before a single comparison, so 100x is not reachable by rewriting this loop.
Sublinear retrieval requires an index: pgvector's HNSW already provides it for PostgreSQL. The same
bound applies to the other two named hot paths - AES-GCM/frame-codec/script-render run at 0.28–1.03
µs/op against hardware intrinsics (100x would be 3–10 ns/op, below a call), and the CI pipeline's
27 minutes are dominated by downloading a 137 MiB dependency closure, not by code this gate can compile.

## What it does not measure

PostgreSQL deployments use pgvector's `<=>` cosine operator with an HNSW index (`idx_kb_chunk_embedding`).
That path is exercised by the real-engine suite (`tools/real-engines.sh postgres`), not by this in-process
test: a JDBC round trip and an index build are properties of the engine and the host, not of the ranker.

The ceiling in the test is deliberately generous (2 s for 10k). It exists to catch a regression that turns the
linear scan into something quadratic, not to promise a production latency figure. Re-run:

```bash
./mvnw -B -ntp -pl :next-aigc -am -Dtest=KbEmbeddingBenchmarkTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

The console's retrieval bench prints the server-side `tookMillis` for each mode on every run, so an operator can
compare the same query against the tenant's real corpus without a separate benchmark job.

# Knowledge base retrieval benchmark

Measured 2026-12-05 on the development machine (`KbEmbeddingBenchmarkTest`, JDK 25, topK=10).

| chunks | mode | latency |
|---:|---|---:|
| 1,000 | in-process vector scan | 2 ms |
| 10,000 | in-process vector scan | 12 ms |

## What this measures

The test builds deterministic 24-word chunks, embeds each with the 256-dimensional offline
`KbHashingEmbedder`, and ranks every chunk against one query vector. This is the ranker MySQL and SQLite use
because they have no vector operator; it is also the fallback path if a PostgreSQL deployment has not created
the pgvector extension yet.

Production ingestion and queries use `OpenAiCompatibleKbEmbedder` (an OpenAI-compatible `/embeddings` call with
`dimensions=256`), so this benchmark deliberately excludes model network latency. It answers the ranking
question only: whether the in-process cosine scan still fits the linear-scan budget.

## What it does not measure

PostgreSQL deployments use pgvector's `<=>` cosine operator with an HNSW index (`idx_kb_chunk_embedding`).
That path is exercised by the real-engine suite (`tools/real-engines.sh postgres_gate`), not by this in-process
test: a JDBC round trip and an index build are properties of the engine and the host, not of the ranker.

The ceiling in the test is deliberately generous (2 s for 10k). It exists to catch a regression that turns the
linear scan into something quadratic, not to promise a production latency figure. Re-run:

```bash
./mvnw -B -ntp -pl next-core -am -Dtest=KbEmbeddingBenchmarkTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

The console's retrieval bench prints the server-side `tookMillis` for each mode on every run, so an operator can
compare the same query against the tenant's real corpus without a separate benchmark job.

# Search results

One row per phase, every number from a run of `SearchEvaluationTest`
(`./mvnw -pl common,product-service verify -Peval`). Quality is measured on the 5,000-product
evaluation catalogue against the 50 judged queries in
`product-service/src/test/resources/search-eval/queries.json`, which are still a **draft** written
by Claude Code (see SEARCH_PROGRESS.md). Latency is server-side (the service call, no HTTP) on all
50,000 products: 100 warm-up searches, then 1,000 measured.

Definitions (`SearchMetrics`): recall@10 is capped at min(10, relevant); NDCG@10 uses gain
2^grade - 1; MRR@10 counts the first result graded 2 or 3; zero-result is the share of queries
that should find something but returned nothing; "nothing found" is the share of the four
should-find-nothing queries that correctly returned nothing.

Machine: Windows 11, 16 logical cores, PostgreSQL 16 + pgvector 0.8.6 in Docker (Testcontainers).

## Quality and latency by phase

| Phase | Variant | Holdout recall@10 | Holdout NDCG@10 | Tuning NDCG@10 | All NDCG@10 | All MRR@10 | Zero-result | Nothing found | p50 ms (50k) | p95 ms (50k) |
|---|---|---|---|---|---|---|---|---|---|---|
| 0 baseline | keyword only | 0.450 | 0.470 | 0.572 | 0.541 | 0.584 | 0.196 | 0.75 | 4.5 | 10.9 |
| 2 bug fixes | keyword only | 0.450 | 0.470 | 0.572 | 0.541 | 0.584 | 0.196 | 0.75 | 3.9 | 10.2 |

## Notes per row

**Phase 0, baseline (keyword only).** The search code as it was on `main` (118052d), run in a
separate worktree with only the harness added. The keyword-only path is the service's own
fallback when the query cannot be embedded.

- The **keyword + Gemini baseline was not measured.** The `GEMINI_API_KEY` on this machine is on
  Gemini's free tier: embedding the evaluation catalogue was refused with `RESOURCE_EXHAUSTED`
  after about 1,000 products (product id 996), and kept being refused after the per-minute window
  reset, which is the daily quota. At that rate the 5,000-product catalogue takes five days, and
  the 50,000-product one fifty. There is therefore no Gemini row anywhere in this file.
- Per type (all queries): brand 1.000, multi 0.788, code 0.781, hinglish 0.667, price 0.463,
  category 0.400, typo 0.190, vague 0.089 NDCG@10.
- Failures worth naming: "iphone15", "headfone", "guitr", "sneekers", "chappal", "joote" and
  "footwear" return nothing; "laptops" ranks laptop backpacks first, because no laptop's name
  contains the word; "washing machine" returns 139 products (the word "machine").
- The quality run's own per-query timings (p50 14.2 ms, p95 29.4 ms at 5,000 products) are higher
  than the 50,000-product benchmark because each query runs once, cold, and the old code ran a
  separate count query; the latency budget is judged on the benchmark.
- Latency budget: p95 at or under **150 ms** at 50,000 products, as asked. The baseline uses 7% of
  it, so the budget stands.

**Phase 2, bug fixes (keyword only).** Identical quality, as expected: the judged queries set no UI
filter and no explicit sort, and the fixes are in filtering, sorting, counting and the vector
list. What changed is covered by `SearchCandidateIntegrationTest` and
`EmbeddingTextIntegrationTest` instead. p95 fell from 10.9 to 10.2 ms: a text search is now one
statement, where it used to run its candidates twice (once for the page, once for the count).
The relative vector cutoff is measured and tuned in Phase 3, with the first vector model this
machine can run.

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
| 3 local embeddings | keyword + multilingual-e5-small (kept) | 0.671 | 0.652 | 0.692 | 0.680 | 0.756 | 0.109 | 0.75 | 11.0 | 18.4 |
| 3, not kept | keyword + bge-small-en-v1.5 | 0.571 | 0.558 | 0.668 | 0.634 | 0.647 | 0.130 | 0.75 | 10.6 | 17.1 |
| 4 query understanding | keyword + bge-small + understanding (kept) | 0.671 | 0.735 | 0.829 | 0.800 | 0.856 | 0.043 | 0.75 | 34.5* | 63.6* |
| 4, not kept | keyword + e5 + understanding | 0.686 | 0.739 | 0.810 | 0.789 | 0.854 | 0.065 | 0.75 | - | - |
| 5 retrieval | keyword + bge + trigram, weighted RRF (kept) | 0.686 | 0.740 | 0.861 | 0.824 | 0.875 | 0.043 | 0.75 | 40.1* | 78.1* |
| 6 ranking | + rating 0.1, in-stock 0.1 (kept) | 0.693 | 0.742 | 0.864 | 0.827 | 0.877 | 0.043 | 0.75 | 18.6 | 28.9 |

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

**Phase 3, local embedding model.** Search embeds in process; Gemini is no longer involved. Both
candidate models were run, each at its own tuned vector cutoff (e5 0.16, bge 0.35; margin 0.10),
and both latency rows are the **uncached** figures: the query-vector cache is emptied before every
search, so each one pays for embedding its query.

- **Choosing the cutoffs (tuning queries only).** Full sweep in
  [docs/search-eval/phase3-cutoff-sweep.md](docs/search-eval/phase3-cutoff-sweep.md): 11 maximum
  distances x 7 margins per model. Looser cutoffs score slightly higher (e5 0.707 at 0.18, bge
  0.673 at 0.50) but answer a nonsense query with its nearest neighbours: "nothing found" on the
  tuning queries drops from 0.67 (keyword search) to 0.33 or 0. The chosen cutoff is the loosest
  that keeps it at 0.67.
- **Choosing the model (tuning NDCG@10 at those cutoffs):** e5 0.692, bge 0.668. bge with its
  query instruction ("Represent this sentence for searching relevant passages: ") scored 0.659
  at its own matching cutoff, so the instruction stays off.
- Where e5 wins over keyword search (NDCG@10, all queries): category 0.400 to 0.940, typo 0.190 to
  0.498, code 0.781 to 0.946, multi-attribute 0.788 to 0.885. Unchanged: brand (1.000),
  Hinglish (0.667: "chappal" and "joote" still find nothing). Vague queries stay poor (0.092).
- Latency, 50,000 products: p95 18.4 ms uncached, 14.6 ms with the query cache warm (budget
  150 ms). Keyword-only search measured in the same run: p95 11.0 ms.
- Embedding the catalogue (16 cores, during the evaluation): 50,000 products in 153.8 s with e5
  (325/s), 141.3 s with bge (354/s). Loading and warming the model: 1.6 s for e5, 5 ms for bge.
- "washing machine" (should find nothing) still returns 140 products (139 with keyword search
  alone, matching the word "machine"); Phase 4's query understanding is where that is addressed.
- Memory of the Product container as built (`docker stats`, the image's `-Xmx512m`, 96 seed
  products, after 300 distinct searches): **e5 1.23 GiB, bge 676 MiB** (1.19 GiB and 653 MiB just
  after startup). ONNX Runtime's memory is native, outside the heap limit. The whole dev stack
  (five services, PostgreSQL, Redis, nginx) with e5 used 3.08 GiB in the same state; the deploy
  target has 4 GB. Peak memory during a 50,000-product embedding job inside the container was not
  measured (Docker stopped when this machine's disk filled). See question 2 in
  SEARCH_PROGRESS.md.
- Earlier runs in this phase showed ~240 ms per search: the generic-plan problem described in
  SEARCH_PROGRESS.md, fixed before these numbers were taken.

**Phase 4, query understanding.** Spelling, synonyms, attributes and a department guess before
retrieval (SEARCH_PROGRESS.md has what each part does). Quality from the final run; the e5 row
from the run before it, with identical code and settings.

- **Effect on the same model (bge, understanding off and on, same run):** holdout recall@10
  0.571 to 0.671, holdout NDCG@10 0.558 to 0.735, tuning NDCG@10 0.668 to 0.829. Biggest gains by
  type: typo 0.190 to 0.886, price 0.370 to 0.822, Hinglish 0.667 to 0.833 ("chappal" via a
  synonym). Keyword-only search gains too: holdout NDCG@10 0.470 to 0.701.
- **The model choice changed.** With understanding on, bge leads on the tuning queries (0.829
  against e5's 0.810), because spelling correction now does what e5's sub-word vocabulary did for
  typos. By the Phase 3 rule (choose on tuning NDCG@10) bge is the default, and it costs about
  550 MB less memory. On the holdout the two are level (NDCG@10 0.735 against 0.739, recall@10
  0.671 against 0.686); the holdout did not take part in the choice.
- **Against the kept Phase 3 row:** holdout recall@10 0.671 to 0.671 (unchanged), holdout NDCG@10
  0.652 to 0.735. Both hold or improve, so the phase is kept.
- **Spelling false positives found on the tuning queries and fixed before the numbers above:**
  "airline ticket" (should find nothing) was corrected to "airline cricket" and found 21 products;
  "kurta for diwali" became "kurta for wali". Ordinary English words are now never corrected and
  words up to six letters get one edit (SEARCH_PROGRESS.md).
- **Category boost:** swept 0 to 0.05 on the tuning queries; tuning NDCG@10 stayed at 0.807-0.808
  (e5) and 0.832 (bge) throughout. No value helps, so it is off (0).
- \* **Latency, read with care.** The 50,000-product run was slowed by other load on this machine:
  keyword-only search with no understanding, the same code path as the Phase 3 row, measured p95
  28.1 ms here against 11.0 ms then, and embedding ran at 136 products/s against 354/s. Within the
  run, understanding added 6.4 ms to keyword search's p95 (28.1 to 34.5) and 15.2 ms to bge's
  uncached p95 (48.4 to 63.6). Even so loaded, p95 stays under the 150 ms budget. Phase 5
  re-measures on a quiet machine.

**Phase 5, retrieval.** A third candidate list (trigram word similarity on product names) and
weighted fusion. Settings chosen on the tuning queries, one at a time:

| setting | values tried (tuning NDCG@10) | chosen |
|---|---|---|
| trigram weight | 0: 0.818, 0.25: 0.835, 0.5: 0.836, 1: 0.850, 1.5: 0.847, 2: 0.849 | 1 |
| vector weight (trigram 1) | 1: 0.850, 1.25: 0.861, 1.5: 0.861, 2: 0.855 | 1.25 |
| keyword weight (trigram 1) | 0.5: 0.856, 0.75: 0.857, 1: 0.850 | 1 (one change at a time; vector weight moves the same balance) |
| skip vector for model numbers | off: 0.829, on: 0.818 | off |
| RRF k | 20: 0.816, 40/60/100: 0.818 | 60 |

- Against Phase 4: holdout recall@10 0.671 to 0.686, holdout NDCG@10 0.735 to 0.740; tuning
  NDCG@10 0.829 to 0.861. Kept.
- The trigram list also runs when understanding is off, so the keyword-only rows moved too
  (keyword-raw all-query NDCG@10 0.541 to 0.589).
- \* Latency again on a loaded machine: keyword-raw measured p95 31.0 ms in this run (11.0 ms on
  the quiet Phase 3 run, 28.1 ms in Phase 4's), and embedding ran at 148 products/s (354/s quiet).
  bge's uncached p95 of 78.1 ms is within the 150 ms budget even so; a quiet-machine figure is
  still owed.

**Phase 6, ranking.** Relevance (scaled to 1 at the top) plus weighted features from
`product_signal`. Swept on the tuning queries, one at a time:

| setting | values tried (tuning NDCG@10) | chosen |
|---|---|---|
| rating weight | 0: 0.861, 0.02: 0.861, 0.05: 0.861, 0.1: 0.862, 0.2: 0.858, 0.3: 0.857, 0.5: 0.855 | 0.1 |
| in-stock weight | 0: 0.861, 0.02: 0.861, 0.05: 0.863, 0.1: 0.864, 0.2: 0.864, 0.5: 0.860 | 0.1 |
| sales weight | not measurable: the evaluation catalogue has no orders | 0 |

- Against Phase 5: holdout recall@10 0.686 to 0.693, holdout NDCG@10 0.740 to 0.742. Kept. The
  judgments grade relevance only, so these weights act as tie-breakers here; their real test is
  online (Phase 9).
- **Latency on a quiet machine** (embedding ran at 352/s, as in Phase 3): uncached p95 28.9 ms,
  p99 39.7 ms; warm p95 27.1 ms; keyword-only p95 16.5 ms. This is the first quiet-machine figure
  since Phase 3 and covers everything added in Phases 4 to 6: from 17.1 ms (bge, Phase 3) to 28.9
  ms, within the 150 ms budget.

**Phase 7, autocomplete.** Not part of the judged-query quality (no row in the table above): the
suggestions are measured for speed. Every prefix of every judged query from two letters on, at
50,000 products, after a warm-up of two full passes; 1,000 calls measured:

| suggestions | p50 ms | p95 ms | p99 ms | max ms |
|---|---|---|---|---|
| typed | 2.4 | 3.2 | 3.8 | 6.0 |
| typed while browsing a department | 2.3 | 2.8 | 3.4 | 4.3 |

- Target p95 under 30 ms: met. With the first version's warm-up of only 100 calls, the plain
  case measured p95 19.6 ms: the first thousand or so calls after a refresh run against a cold
  cache. Still under target, and the reason the warm-up is now two full passes.
- Popular searches, recent searches and the department ranking are covered by
  `SuggestionIntegrationTest`, `RecentSearchesTest` and `ApiAuthorizationTest`; their usefulness
  can only be measured online (Phase 9).

**Phase 9, online measurement.** No ranking change, so no new row: the quality run after it
matched Phase 6 exactly (holdout recall@10 0.693, NDCG@10 0.742), and bge's uncached p95 at
50,000 products was 29.9 ms (28.9 ms in Phase 6), with stage timers and per-request settings in
the path. Event writes are queued in memory, so a search does not wait on them.

- Suggestions measured p95 27.5 ms in that run instead of 3.2 ms. Traced: for about 30 seconds
  after a 50,000-product import, suggestions took about 14 ms each, then 2.5 ms again, with no
  application thread busy meanwhile, so the work was inside PostgreSQL. It appears only when a
  bge run preceded the import in the same database. Not fully explained (a checkpoint after the
  bulk write is the likeliest cause, unconfirmed); steady-state p95 is 3.5 ms. In production it
  would follow a bulk import, not ordinary traffic.

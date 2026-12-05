# Search upgrade: progress

Working notes for the search rebuild (local embeddings, bug fixes, the full pipeline). Read this
first when resuming: phases are listed in order with their state, and open questions for the
owner are collected at the end.

Search lives in `product-service` (the microservices split is done). Branch: `search-upgrade`.

## Phases

| Phase | State |
|---|---|
| 1. Evaluation harness and baseline | done |
| 2. Known search bugs | done |
| 3. Local embedding model | not started |
| 4. Query understanding | not started |
| 5. Retrieval | not started |
| 6. Ranking | not started |
| 7. Autocomplete | not started |
| 8. Personalisation | not started |
| 9. Online measurement | not started |
| 10. Documentation | not started |

## Phase 1: evaluation harness

- Catalogue: `tools/generate_catalogue.py --seed 20260916 --count 50000` (the option already
  existed). `tools/draft_judgments.py` takes every tenth row as the 5,000-product quality set and
  writes both catalogues, gzipped, to `product-service/src/test/resources/search-eval/`.
- Judgments: `search-eval/queries.json`, 50 queries over 9 types (code, brand, category, vague,
  typo, price, hinglish, multi, null), 35 tuning / 15 holdout, balanced by type. Every grade is a
  rule over the product's fields, written per query in `draft_judgments.py`, so a correction is a
  one-line edit and a re-run.
- Runner: `SearchEvaluationTest` (tag `eval`), `./mvnw -pl common,product-service verify -Peval`.
  Writes `product-service/target/search-eval/report.md`, `report.json`, `latency.md`,
  `latency.json`.
- Baseline: keyword only, measured on the unchanged code in a separate worktree. The keyword +
  Gemini baseline could not be measured: the key's free tier refuses embeddings after about 1,000 a
  day (see SEARCH_RESULTS.md). The harness skips a variant whose catalogue could not be fully
  embedded instead of reporting numbers for part of it.
- Latency budget: p95 150 ms at 50,000 products stands; the baseline's p95 is 10.9 ms.
- The evaluation deletes the 96 seed grocery products before loading its catalogue: the judgments
  only cover generated products, and an unjudged product counts as irrelevant wherever it ranks.

## Phase 2: known search bugs

Each bug has a test in `SearchCandidateIntegrationTest` or `EmbeddingTextIntegrationTest`, run
first against the unchanged code: 8 of the 9 tests failed there.

1. Explicit sorts (price, rating, name, discount) list every keyword match with filters applied,
   uncapped; the total is exact.
2. Filters are inside both candidate lists. The vector list sets
   `hnsw.iterative_scan = relaxed_order` (pgvector 0.8.6 here; checked once with
   `SELECT extversion ...`), or widens `ef_search` on older pgvector.
3. Creating or editing a product publishes `ProductChanged`; `ProductEmbeddingListener` embeds it
   after commit, asynchronously. If embedding fails the stale vector is cleared so the embedding
   job picks the product up.
4. The embedded text is name, brand, category and description only.
5. The keyword candidate list orders by rank before its LIMIT. **This test could not be made to
   fail:** PostgreSQL computes `row_number() OVER (ORDER BY ts_rank ...)` by sorting, so the old
   `LIMIT 200` happened to keep the best rows. The order was never guaranteed, so the explicit
   `ORDER BY` stays, and the test stays as a guard.
6. The total comes from `count(*) OVER ()` in the search statement; a page past the end reruns it
   once for the total.
7. Vector hits must be within `app.search.vector-margin` of the query's best hit and under
   `app.search.max-vector-distance`. Default margin 0.10 for now; tuned in Phase 3, because no
   vector model could run in Phase 2 (Gemini quota).

## Questions for the owner

1. **Please review the draft judgments.** `product-service/src/test/resources/search-eval/queries.json`
   is marked `"status": "draft"`: Claude Code wrote every grade, from the rules in
   `product-service/tools/draft_judgments.py`. Correct the rules (or the JSON), re-run the script
   and the evaluation, and change the status to `reviewed`. Every number in SEARCH_RESULTS.md was
   measured against the draft.

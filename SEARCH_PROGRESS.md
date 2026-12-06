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
| 3. Local embedding model | done |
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

## Phase 3: local embedding model

- Gemini is out of search entirely: `SearchEmbedder` (interface), `OnnxSearchEmbedder`,
  `CachingSearchEmbedder` (Caffeine, 10,000 query vectors, 24 h), `SearchEmbedderConfig` (loads
  and warms the model at startup). Gemini remains for the chat assistant only; search runs with
  no `GEMINI_API_KEY`.
- Column `vector(384)`, HNSW `m = 16, ef_construction = 128`. `EmbeddingColumn` resizes an
  existing 768-wide column and records the model that wrote the vectors as the column's comment:
  bge and e5 are both 384 wide, so a width check alone would have mixed them silently.
- `EmbeddingJobService` rewritten: batches of 256, three tries per batch, products/second in its
  status (shown on the admin catalogue page instead of the Gemini quota banner).
- **Winner: multilingual-e5-small (quantized).** Higher tuning NDCG@10 than bge with or without
  the query instruction, at every cutoff where it still finds nothing for nonsense queries as
  often as keyword search (sweep in SEARCH_RESULTS.md). Its files are not in a jar: the image
  downloads them at build time, pinned to revision `761b726` and checked by SHA-256;
  `tools/fetch-e5-model.sh` does the same for local runs. Tests use bge (in its jar).
- Cutoffs, tuned on the tuning queries only: max vector distance 0.16 for e5 (0.35 for bge),
  margin 0.10 (flat between 0.06 and 1.0, so it is not doing much once the maximum is right).
- **Found while measuring: generic plans.** From about the tenth run of the same statement the
  JDBC driver's server-side prepare let Postgres switch the search to a generic plan, which cannot
  fold the `CAST(:x) IS NULL OR ...` filters and took ~250 ms instead of ~8 ms. Search and facets
  now `SET LOCAL plan_cache_mode = force_custom_plan`. Not measured on `main`'s hybrid
  statement, which needs Gemini vectors; its keyword-only statement did not show it.
- The harness now vacuums and analyses after each bulk load or re-embedding, so timings are not
  of autovacuum.
- **Found while checking the image: Product would not start without `GEMINI_API_KEY`**, because
  the Gemini chat client refuses a blank key when it is built. With no key the chat model is now a
  stand-in that fails per message, which the assistant already answers from search results.
  Verified in the container: it starts, and search answers with no key set (`GeminiConfigTest`).

## Questions for the owner

1. **Please review the draft judgments.** `product-service/src/test/resources/search-eval/queries.json`
   is marked `"status": "draft"`: Claude Code wrote every grade, from the rules in
   `product-service/tools/draft_judgments.py`. Correct the rules (or the JSON), re-run the script
   and the evaluation, and change the status to `reviewed`. Every number in SEARCH_RESULTS.md was
   measured against the draft.
2. **e5 or bge on a 4 GB host?** The Product container measured 1.23 GiB with e5 and 676 MiB
   with bge; the whole stack with e5 used 3.08 GiB of the t3.medium's 4 GB, with almost no data
   and before the embedding job's peak (not measured). e5 is the default because it measured
   better (holdout NDCG@10 0.652 against 0.558). If the host runs short, set
   `SEARCH_EMBEDDING_MODEL=bge-small-en-v1.5-q` and `SEARCH_MAX_VECTOR_DISTANCE=0.35` on Product
   and run the embedding job (2-3 minutes per 50,000 products here); the other way out is a
   larger instance. Much of e5's lead is on typos, which Phase 4's spell correction also targets,
   so the two are compared again after Phase 4.

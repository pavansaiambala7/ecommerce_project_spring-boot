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
| 4. Query understanding | done |
| 5. Retrieval | done |
| 6. Ranking | done |
| 7. Autocomplete | done |
| 8. Personalisation | not started (after 9: it needs 9's events) |
| 9. Online measurement | done |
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
- **Phase 3 winner: multilingual-e5-small (quantized)**, replaced by bge in Phase 4 (below).
  Higher tuning NDCG@10 than bge with or without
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

## Phase 4: query understanding

`search/understanding/`: `QueryUnderstanding.parse()` runs, in order, `TextNormaliser` (NFKC,
lower case), `AttributeExtractor`, `SpellCorrector`, `SynonymService`, `CategoryClassifier`, and
returns a `ParsedQuery` with every rule that fired (logged at debug).

- **Attributes.** Price (under/below/above/between, ₹, rs, "5k"), brand (longest first, so "red
  chief" is a brand, not a colour), colour, gender, size, and a department only when it is the
  whole remaining query ("laptop under 50000" yes, "laptop bag" no). Price, brand and department
  become filters; a filter set in the UI always wins. Colour, gender and size narrow the results
  only if something survives them, otherwise the search runs again without them.
- **Spelling.** SymSpell (symmetric delete, distance 2, optimal string alignment) over the words
  of every product name, brand and description, most frequent of the closest wins. Never
  corrected: brands, synonym terms, words with digits, words under 4 letters, and **ordinary
  English** (`EnglishWords`: the 21,700 whole words of the bge tokenizer's vocabulary, already in
  the jar). Words up to 6 letters get one edit. Both rules came from the tuning queries: without
  them "airline ticket" became "airline cricket" and "kurta for diwali" became "kurta for wali".
  A correction is returned as `correctedQuery` (absent when none) and the search page shows
  "Showing results for ...".
- **Synonyms.** Table `search_synonym` (one-way or two-way, phrases allowed), seeded in
  data.sql with 24 rows; `GET/POST/DELETE /api/admin/search/synonyms` (admin), routed by the
  gateway. **No seeded synonym contains a word from a holdout query** (checked by script): the
  holdout's "joote" is still unknown, on purpose.
- **Keyword matching.** One `plainto_tsquery` per word or synonym, every word required (any word
  as the fallback), all bound parameters. Model numbers also try the split form ("iphone15" and
  "iphone 15"). Filler words ("best", "something", "need") are dropped unless that leaves nothing.
- **Category prediction.** Multinomial Naive Bayes on product titles, retrained with the rest
  after every import and every 15 minutes. Used as a fused-score boost; the sweep on the tuning
  queries found no value that helps (`app.search.category-boost` stays 0, so it is **off**).
- `app.search.understanding` switches all of it off (`SEARCH_UNDERSTANDING=false`).
- **Model re-check, as promised in Phase 3.** With understanding on, bge leads on the tuning
  queries, so **bge-small is the default again** and the image no longer downloads e5. That also
  answers question 2 below.

## Phase 5: retrieval

- Three candidate lists, each filtered and cut at 200: keyword (tsquery, ts_rank), vector (HNSW,
  cutoffs from Phase 3) and **trigram** (`word_similarity` of the corrected text to the product
  name, `<%` on the existing `idx_product_name_trgm`). Fused by **weighted** RRF:
  weight / (60 + rank) per list. A list with weight 0 is left out of the statement.
- Tuned on the tuning queries only (sweeps in SEARCH_RESULTS.md): trigram 1.0, vector 1.25,
  keyword 1.0. `rrfK` had no effect between 20 and 100 and stays 60.
- **Skipping the vector list for pure model-number queries measured worse** (tuning NDCG@10 0.829
  without the skip, 0.818 with it), so `app.search.skip-vector-for-codes` is false. Brand-only and
  department-only queries already skip retrieval altogether since Phase 4: they become filters.
- **BM25 (`pg_search`) was not built.** It is a ParadeDB extension, and the database image here
  and in production is `pgvector/pgvector:pg16`, which does not include it. Adding it means a
  different Postgres image for every service's database, which is an infrastructure decision
  (question 3).

## Phase 6: ranking

- Ranking score = relevance x `relevance-weight` (fused RRF score divided by the page's best, so
  1 at the top) + `sales-weight` x sales + `rating-weight` x rating + `stock-weight` x in stock.
  `setRelevanceWeight` refuses anything under 0.5.
- `product_signal` (sales, rating, in-stock, each 0..1) rebuilt by `ProductSignalService` every
  15 minutes and after every import. Rating is a Bayesian average (ten imaginary 3.5-star
  reviews), so one 5-star review does not beat four hundred at 4.6. Sales are log-scaled against
  the best seller over 30 days.
- **`product_sales` comes from Product's own `stock_reservation`, not a new feed from Order.**
  Order already reserves stock in Product for every order (REST) and releases it through its
  outbox on cancel, payment failure, refund or unpaid expiry (30 min). A reservation still held
  and older than the expiry is a sale. No Order change was needed; if Order's expiry changes,
  change `app.search.sales-count-after` with it.
- Weights from the tuning queries: rating 0.1, in-stock 0.1 (each moved tuning NDCG@10 by 0.001
  to 0.003; the judgments grade relevance only, so this is a tie-breaker and was kept because the
  holdout did not drop). **Sales weight is 0**: the evaluation catalogue has no orders, so nothing
  offline can measure it. It is a candidate for the Phase 9 A/B switch.
- **Cross-encoder re-ranking was not built.** It needs a second model (a MiniLM cross-encoder
  export) whose cost per page on this CPU is unmeasured; it would go in behind a flag and only on
  the first page. Left as a next step.

## Phase 7: autocomplete

- **Popular searches:** `SearchQueryLog` counts searches in memory and writes them every 5 s to
  `search_query_stat`. Offered (marked `"kind": "popular"`, at most 3) only when searched at least
  `app.search.popular-min-searches` (5) times and the last search found something. Anything that
  looks like an email, phone or card number is never recorded. Note: 5 searches can be one person
  searching five times; Phase 9's per-session events could raise this to distinct sessions.
- **Recent searches:** per signed-in user in Redis (8 kept, 90 days). `GET`, `POST` and `DELETE
  /api/search/recent` (signed-in only); the search box shows them when focused while empty, with
  "Clear recent searches". Anonymous shoppers get none on purpose: a shared computer would show one
  person's searches to the next. **Correction (found in Phase 9):** as first committed they were
  recorded inside the product search, which is a public path that never reads a token
  (`PublicPathBearerTokenResolver`, so an expired token cannot break browsing) - so nothing was
  ever recorded, and the token the storefront was changed to send was ignored. The storefront now
  posts the search to `POST /api/search/recent` after a signed-in shopper's search, and product
  searches no longer send the token.
- **Department context:** `search_term_category` (words of product names per department),
  rebuilt with the suggestions; `/api/products/suggest?categoryId=` ranks that department's words
  (and its sub-departments') first. The search box sends the dropdown's department, or the one
  being browsed.
- **Typo-tolerant prefixes:** already there (trigram fallback from 4 letters); kept.
- Debounce stays 150 ms; the client cache is now keyed by department too.
- Speed: p95 3.2 ms (2.8 ms in a department) at 50,000 products, target 30 ms.

## Phase 9: online measurement (done before Phase 8)

Phase 8's personalisation needs to know what each shopper clicked and bought; this phase records
it, so it went first.

- `search_event`: one row per search (written by the server) and per click, add to cart and
  checkout (sent by the storefront), with the search's id, the A/B arm, the browser's random
  session id, and the user id when signed in. Deleted after 180 days, nightly at 03:30.
- Every text search's response carries `searchId` (optional field). The storefront remembers, per
  tab, which search led to which product, so an add to cart on the product page and a checkout
  are credited to that search.
- `POST /api/search/events`: batched (at most 50 per request), open to anonymous shoppers, but a
  token sent is read (it is deliberately not one of the public paths) so signed-in events carry
  the user. Rate-limited by the gateway; events whose search id is not a recorded search are
  dropped, so made-up clicks cannot move the rates. The storefront sends every 3 s and on page
  hide, best effort.
- Writes are batched from memory every 2 s, bounded at 50,000 queued (`search.events.dropped`
  counts overflow).
- Micrometer: `search.stage` timers (understand, embed, retrieve, total, with p50/p95), counters
  `search.requests`, `search.zero_results`, `search.corrections`, `search.events.client`,
  `search.events.dropped`. Not exported anywhere yet: actuator only exposes `health`.
- Admin **Search health** page (`/admin/search`, `GET /api/admin/search/health?hours=`): per A/B
  arm, searches, zero-result, correction, click-through, add-to-cart and checkout rates (per
  search), server p50/p95; and the 20 queries that most often found nothing.
- **A/B:** `app.search.experiment.name`, `.treatment-percent`, `.treatment.<setting>=<value>`
  (any SearchProperties setting). Off when no name is set. The arm is a hash of experiment name
  and session id, so a shopper keeps their arm; the treatment runs on a copy of the settings.
  Assigned by session, not account: the search path never sees the account (see above).
- Raw queries are stored in `search_event` for 180 days. They can contain whatever a shopper
  typed, including personal details, unlike the popular-search table, which filters them; this is
  covered by the retention, and is worth stating in the privacy policy.

## Questions for the owner

1. **Please review the draft judgments.** `product-service/src/test/resources/search-eval/queries.json`
   is marked `"status": "draft"`: Claude Code wrote every grade, from the rules in
   `product-service/tools/draft_judgments.py`. Correct the rules (or the JSON), re-run the script
   and the evaluation, and change the status to `reviewed`. Every number in SEARCH_RESULTS.md was
   measured against the draft.
2. ~~e5 or bge on a 4 GB host?~~ **Resolved in Phase 4:** bge measured better once query
   understanding was in, and it uses about 550 MB less (Product container: 676 MiB with bge, 1.23
   GiB with e5). The whole stack's memory with bge was not measured on this machine; with e5 it
   was 3.08 GiB of the t3.medium's 4 GB.
3. **BM25 via ParadeDB `pg_search`?** It needs a Postgres image with the extension (ParadeDB
   publishes its own; check it carries pgvector 0.8), replacing `pgvector/pgvector:pg16` in both compose files and
   on EC2. Not done; say if you want it, and it goes in behind `app.search.bm25` like the other
   lists, kept only if it improves the holdout.

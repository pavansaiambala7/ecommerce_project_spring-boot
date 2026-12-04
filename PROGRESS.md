# Progress

## Working assumptions

- The repository lives at `./shopkart-microservices/` inside the monolith's folder, as the prompt
  says. The monolith's own git ignores it through its local `.git/info/exclude`, so no tracked
  file in the monolith changed.
- `reference-monolith/` is a fresh clone of the monolith at `fd89ed4`, git-ignored here and never
  modified.
- There is no GitHub remote. Commits are local; creating a public repository is left to the
  owner, so the CI workflows are written but cannot run until the repository is pushed.
- No commit carries a co-author trailer, per the owner's standing preference.

## 2026-12-04 — Phase 0: scaffold

**Done**
- `MIGRATION_NOTES.md`: every class and table assigned to a service, every cross-service
  relationship, and eleven places where the code disagrees with the prompt, each with the
  decision taken.
- Parent POM (Boot 3.2.5, Spring Cloud 2023.0.3 for the gateway only), `common` (empty until
  code moves in), `monolith` (the original, unchanged except for Flyway), `gateway`.
- **Flyway removed.** The final schema was not reconstructed by reading the migrations: all
  sixteen were applied to an empty pgvector database with the Flyway CLI and dumped. `schema.sql`
  and `data.sql` were then checked against that database by running both **twice** on an empty
  one and comparing: the schema dumps are identical line for line, the `customer`, `category` and
  `product` tables match by checksum, and `search_term` holds 294 rows in both.
- `search_term` is now created `WITH DATA` and refreshed at the end of `data.sql`, because
  `SuggestionService` refreshes it `CONCURRENTLY`, which fails on a never-populated view
  (MIGRATION_NOTES 5.6).
- Gateway with one route per owning service, every URI pointing at the monolith for now; no
  route for `/internal/**`.
- nginx serving the built SPA with client-route fallback, `/api` proxied to the gateway, and
  `/internal/` answered 404 explicitly (the SPA fallback otherwise answered it with `index.html`).
- `infra/postgres-init.sql` creates the four databases and four logins, each confined to its own
  database; passwords arrive as psql variables from `postgres-init.sh`.
- `docker-compose.yml`: postgres, monolith, gateway, nginx.

**Checks**
- `mvn verify`: **244 tests, 0 failures** (monolith) on `schema.sql` instead of Flyway.
- Through nginx → gateway → monolith: storefront HTML, client routes, categories, search,
  storefront home, Razorpay config, login, and an authenticated cart read all answer 200.
  `/internal/**` answers 404 through both nginx and the gateway.

**Fixed along the way**
- Maven wrapper files arrived with CRLF endings from the Windows clone, putting `\r` in the
  download URL. Normalised, and `.gitattributes` now pins scripts to LF.
- Parallel image builds corrupted a download in the shared Maven cache; the cache mount now uses
  `sharing=locked`.

**Open questions**
- None blocking.

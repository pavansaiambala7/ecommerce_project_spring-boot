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

## 2026-12-04 — Phase 1: boundaries inside the monolith

**Done**
- Every class regrouped under `com.shopkart.{user,product,order,payment}`; temporary glue in
  `com.shopkart.monolith`. Response envelope, exception mapping, request ids, REST security
  handlers and idempotency moved into `common`, delivered by an auto-configuration.
- Cross-service relationships replaced by ids: `Cart.customerId`, `CartProduct` keeps only the
  product id in its key, `Order.customerId`, `OrderItem.productId` plus `product_name` and
  `image_url` snapshots, `Payment.orderId` plus `customerId`. `Product.customer` dropped.
- Callers own their interfaces, shaped like the internal API: Order's `UserDirectory`,
  `ProductCatalog`, `StockReservations`; Payment's `OrderLookup` and `OrderPaymentEvents`;
  Product's `OrderLookup` for the assistant. In-process adapters live only in
  `com.shopkart.monolith.wiring`.
- Stock check-and-decrement moved into Product as **reservations**: rows locked in ascending id
  order, all lines or none, recorded as jsonb, idempotent by reservation id (= order id), and a
  late retry of a released reservation refused. Both order-creation paths use it.
- Order gained `summary`, `recordPaymentSucceeded` (through `canTransitionTo`; refusal returned,
  not thrown) and `recordPaymentRefunded` (direct, as the monolith's refund did).
- `schema.sql` drops the seven cross-service foreign keys, adds the snapshot columns,
  `payments.customer_id` and `stock_reservation`, with an idempotent upgrade section for existing
  databases. Verified twice: with psql against a legacy database holding real orders and
  payments, and by Spring against the compose volume.
- `ModuleBoundaryTest` (ArchUnit): the specified rule - no module touches another's models or
  DAOs - plus a broader one - nothing of another module except the shared principal until phase 2.
  It found two couplings on its first run (MIGRATION_NOTES 12, 13).

**Tests rewritten, and why** (none deleted or skipped)
- `OrderServiceTest`: assertions on a product's quantity (40 → 37 → 40) and on which DAO method
  read it under lock now assert that Order delegates to the reservation; the arithmetic and the
  lock assertion moved, verbatim where possible, to the new `StockReservationServiceTest`, which
  runs against a real database with a `@SpyBean` on the repository.
- `createOrder_shouldThrowWhenInsufficientStock` asserted the order was never saved. It is now
  saved first (the reservation is keyed by its id) and rolled back with the transaction, which
  mocks cannot show; `OrderConcurrencyTest.anOrderWhoseStockCannotBeTakenLeavesNoOrderBehind`
  asserts no row survives, against a real database.
- `OrderStatusTransitionTest`: a fake stock shelf replaces product mocks, so the arithmetic reads
  the same. Its release is deliberately not idempotent, so the double-restore test still catches
  Order releasing twice, which Product's idempotent release would otherwise hide.
- `CartServiceTest.getTotal_shouldSumLineTotalsExactly` → `view_shouldSumLineTotalsExactly`: the
  total is computed where live prices are read; `getTotal` had no caller.
- `PaymentServiceTest`: "the order became PAID/REFUNDED" → "Payment told Order"; whether Order
  accepts is asserted in `OrderServiceTest`.
- `ProductApiControllerTest.getAllProducts_shouldNotExposeOwningUser`: Product has no owner to
  set up; the assertions stay as a guard.
- `OrderApiControllerTest`, `CartProductTest`, `CartIntegrationTest`, `CustomerSupportAgentTest`:
  collaborators and accessors updated; assertions unchanged.

**Checks**
- `mvn verify`: **268 tests, 0 failures** (255 monolith, 13 common). 231 + 24 added.
- `ModuleBoundaryTest`: all eight rules pass.
- End to end through nginx and the gateway: cart priced live (360.00), checkout snapshots the
  product name and resolves the username, stock 150 → 148 with the reservation RESERVED, cancel
  returns it to 150 with the reservation RELEASED.

**Open questions**
- None blocking.

## 2026-12-04 — Phase 2: User extracted

**Done**
- `user-service` (port 8081, `user_db`): accounts, sign-in, refresh rotation, logout, addresses,
  pincode lookup, moved with `git mv` so history follows the files.
- Tokens are RS256. User alone holds the private key (`JWT_PRIVATE_KEY`, PKCS#8, at least 2048
  bits, refused at startup otherwise) and publishes the public half at `/.well-known/jwks.json`;
  the key id is the key's thumbprint. (The issuer kept the monolith's value until phase 5, which
  renamed it `shopkart`; see MIGRATION_NOTES 35.)
- Service tokens: `POST /internal/auth/service-token` exchanges a client id and secret
  (`SERVICE_CLIENTS`, compared in constant time) for a five-minute token with `scope=internal`.
  A service token opens `/internal/**` and nothing else; a user token never opens `/internal/**`.
- Internal API: `GET /internal/users?ids=` and `GET /internal/users/{userId}/addresses/{addressId}`
  (404 for someone else's address, as before).
- `common` gained the outbound side: a token provider that caches until thirty seconds before
  expiry, RestClient-based `@HttpExchange` clients with two-second timeouts and `X-Request-Id`
  propagation, and `RemoteCalls` - up to three retries with backoff on 5xx and timeouts only, a
  circuit breaker per provider, and 404/409/403 from a provider turned back into the exceptions
  the in-process call threw. Plus a shared resource-server setup that ignores the token on public
  paths, as the monolith's filter did.
- Monolith is now a resource server verifying against User's JWKS; controllers take a
  `CurrentUser` built from the token. Order's `UserDirectory` is a REST client to User. The
  monolith's rate limiter, CORS config, JJWT and Bucket4j are gone.
- Gateway: user routes go to User; the token is checked before any service is called; all eight
  rate-limit tiers run on Redis with the monolith's 429 body and `Retry-After`; `X-Request-Id`
  assigned at the edge; an unreachable service is a 503 in the envelope; `/internal/**` is 404.
- Compose: Redis and User added; nginx re-resolves the gateway (a recreated gateway otherwise left
  nginx pointing at a dead address).

**Tests moved or rewritten, and why** (none deleted or skipped)
- `JwtServiceTest` moved to User and rewritten for RS256: the same cases (id as subject, tampered
  token, foreign key, garbage, refusing to start without a key, too-short key, random refresh
  tokens) plus service tokens, the published key set carrying no private parts, and escaped-newline
  keys. `UserServiceTest` and `GeoServiceTest` moved unchanged.
- `ApiAuthorizationTest`: the eleven rows for user, address, geo and sign-in paths moved to User's
  `UserServiceIntegrationTest`, now with real tokens instead of a mocked principal. Two rows added
  for invalid tokens on public and protected paths.
- `StorefrontIntegrationTest.addresses_shouldKeepExactlyOneDefaultAndStayPrivate` moved to User's
  `AddressServiceIntegrationTest`, assertions unchanged. The checkout snapshot test now edits the
  address in a stub of User; the assertion (the order keeps the old line) is unchanged.
- `CartIntegrationTest`, `OrderConcurrencyTest`: lisa's id came from the `customer` table, which
  the monolith no longer has; it is now the seeded id, 2. `StubUserDirectory` stands in for User in
  the monolith's integration tests; the real client is tested against WireMock
  (`RestUserDirectoryTest`).
- `RateLimitFilterTest` deleted with the monolith's limiter; its cases (limit per tier, 429 body,
  Retry-After, tiers independent) are covered by `GatewayIntegrationTest` against real Redis.

**Checks**
- `mvn verify`: **298 tests, 0 failures** - common 21, user-service 55, monolith 211, gateway 11.
- Through nginx → gateway → services: register, login, refresh rotation (the old refresh token
  then answers 401), logout-all (every refresh token then 401), address create and list, checkout
  reading the address from User over HTTP with a service token (stock 148 → 146, username
  resolved), checkout to an address that is not yours → 404, sixth sign-in attempt in a minute →
  429 with `Retry-After: 12` and the monolith's message, `/internal/users` → 404 at nginx and at the
  gateway.
- Search baseline for phase 3: the 50,000-row catalogue imported (38,636 rows; 11,364 name
  departments the tree does not have, as in the monolith) and twenty fixed queries recorded with
  `scripts/search-snapshot.sh`.

**Open questions**
- None blocking. MIGRATION_NOTES 15-22 record this phase's decisions, notably rate limits keyed
  by user id when signed in (the prompt) rather than by address only (the monolith).

## 2026-12-05 — Phase 3: Product extracted

**Done**
- `product-service` (port 8082, `product_db` with pgvector and pg_trgm): catalogue, departments,
  CSV import, embedding job, hybrid search, suggestions, storefront, stock reservations and the
  shopping assistant, moved with `git mv`.
- Internal API: `GET /internal/products?ids=`, `POST /internal/reservations` (all lines or none;
  404 unknown product, 409 short stock; keyed by order id, so a retry answers with the first
  result) and `POST /internal/reservations/{id}/release` (idempotent).
- Order's `ProductCatalog` and `StockReservations` are one REST client; every call is retryable
  because reserve and release are keyed. A short-stock 409 comes back as the same
  `BusinessRuleException`, never retried.
- The assistant's conversations live in Redis (an hour after the last turn, as before); it asks
  Order's new `GET /internal/orders/{id}` with the shopper's own token, and Order shows a shopper
  only their own orders (404 otherwise), a service any order.
- `product_db` drops the unmapped `product.customer_id`. The monolith's schema no longer creates
  the catalogue tables; its cross-table backfills moved to `scripts/migrate/legacy-upgrade.sql`.
- `scripts/migrate-data.sh`: refuses to run without `CONFIRM=replace`; brings the monolith's
  database to the boundary shape, then copies each service's tables column by column (generated
  columns recomputed by the target, columns only the source has left behind), moves every serial
  sequence past the copied ids and refreshes the suggestion view.
- `scripts/search-snapshot.sh`: twenty fixed queries against `/api/search` and
  `/api/products/search`, printed as id lists for diffing.

**Tests moved or rewritten, and why** (none deleted or skipped)
- All of Product's tests moved with it. `StorefrontIntegrationTest` moved too, less its checkout
  case, which is Order's and went to Order's `CartIntegrationTest` unchanged in substance.
- `OrderConcurrencyTest` became Product's `ReservationConcurrencyTest`: the same three races, now
  over HTTP against the reservation endpoint as Order calls it, with twenty contenders, plus a
  reservation retried twenty times at once taking the stock once. Its rollback case stayed with
  Order.
- The catalogue rows of the authorization matrix moved to Product's `ApiAuthorizationTest`.
- Order's integration tests use `StubCatalogue` (Product's reservation rules, in memory); the REST
  client is tested against WireMock (`RestProductCatalogTest`), Product's side by
  `InternalProductApiTest`.
- `CustomerSupportAgentTest` passes an in-memory memory store instead of cache sizes.

**Checks**
- `mvn verify`: **317 tests, 0 failures** - common 21, user-service 55, product-service 98,
  monolith 132, gateway 11.
- Reservation concurrency: twenty simultaneous reservations for the last five units sell exactly
  five, refuse fifteen, and leave stock at zero; the one-unit and mixed-quantity races hold too.
- Search: after copying the 50,000-row catalogue into `product_db` with `migrate-data.sh`, the
  twenty fixed queries return **identical ids in identical order** on both endpoints (40 result
  lines diffed against the monolith's baseline).
- 50k import into Product through the gateway: 50,000 rows read, 38,636 updated, 11,364 skipped
  for unknown departments - the monolith's numbers.
- End to end through the gateway: cart priced live, checkout reserves (146 → 144, RESERVED),
  over-buying is refused with the monolith's message, cancel releases (→ 146, RELEASED), and the
  assistant's question about an order reaches Order with the shopper's token.

**Fixed along the way**
- The shopper's token was erased by Spring Security after authentication, so the assistant could
  not pass it on (MIGRATION_NOTES 26). Found by the end-to-end check; now covered by a
  filter-chain test.

**Open questions**
- None blocking.

## 2026-12-05 — Phase 4: Payment extracted

**Done**
- `payment-service` (port 8084, `payment_db`): cash-on-delivery and Razorpay payments, the signed
  webhook, refunds, `Idempotency-Key` replays, moved with `git mv`.
- Transactional outbox and relay in `common` (MIGRATION_NOTES 29). Payment tells Order
  `payment-succeeded` and `payment-refunded` through it; Order gained both internal endpoints,
  keyed by payment id, a refused payment answering 409.
- Payment reads an order's owner, status and total from `GET /internal/orders/{id}` with its own
  service token.
- The monolith now holds only Order: no public paths, no Razorpay, Caffeine or catalogue
  dependencies.

**Tests moved or rewritten, and why** (none deleted or skipped)
- `PaymentServiceTest` and `RazorpayGatewayTest` moved unchanged; "Payment told Order" is now
  "Payment wrote the outbox message", through the same interface.
- The payment rows of the authorization matrix moved to Payment's `ApiAuthorizationTest`, with
  two added (Razorpay config is public, starting a payment is not).
- New: `OutboxRelayIntegrationTest` (no message without a committed transaction, delivery as the
  service, Order down then back, refusal reported once, malformed parked) and Order's side of the
  payment events in `InternalOrderApiTest` (repeat harmless, cancelled order refused, a shopper
  cannot report a payment).

**Checks**
- `mvn verify`: common 21, payment-service 34, monolith 107, all passing; user-service 55,
  product-service 98 and gateway 11 unchanged since phase 3.
- End to end through the gateway: COD payment → order PAID via the outbox (delivered on the first
  attempt); admin refund → REFUNDED; unsigned webhook → 401; Razorpay config public.

**Open questions**
- None blocking.

## 2026-12-06 — Phase 5: Order extracted, monolith removed

**Done**
- `order-service` (port 8083, `order_db`): carts, orders, the order lifecycle, idempotent
  replays. The `monolith/` module is gone; what was left of it moved here with `git mv`, its
  application class replaced by `OrderServiceApplication` in `com.shopkart.order`.
- Checkout through `RESERVING` (MIGRATION_NOTES 31): the order commits as `RESERVING`, stock is
  reserved with no transaction open, then a second transaction prices it and makes it `CREATED`.
  A refusal deletes it again; an outage leaves it for the sweeper, which every minute cancels
  orders `RESERVING` for over two minutes and releases their stock.
- Stock goes back through Order's outbox (cancel, refund, admin status change, sweeper), so a
  cancellation neither fails nor loses its units while Product is down.
- The JWT issuer is `shopkart`; `git grep -i jtspringproject` returns nothing.
- Gateway routes default to each service's port; compose runs the four services with no monolith.
- `scripts/e2e.sh`: thirteen checks through the public entry point only.

**Tests moved or rewritten, and why** (none deleted or skipped)
- Order's tests moved with it. `ModuleBoundaryTest` (ArchUnit) is deleted: it guarded module
  boundaries inside one process, and with each service in its own Maven module the compiler now
  refuses what it caught (MIGRATION_NOTES 33).
- `OrderServiceTest`, `CartServiceTest`, `OrderStatusTransitionTest` run the new stepwise
  transactions immediately (`ImmediateTransactions`); the short-stock case now also asserts the
  RESERVING order is deleted. New: saved as RESERVING before Product is asked; left RESERVING on
  an outage; the sweeper cancels only orders still RESERVING; and, against PostgreSQL, a checkout
  that cannot reach Product is swept up with its stock returned.
- `RestProductCatalogTest`: release is now an outbox message, not a call.

**Checks**
- `mvn verify`: **328 tests, 0 failures** - common 21, user-service 55, product-service 98,
  payment-service 34, order-service 109, gateway 11.
- `scripts/e2e.sh` against the compose stack: **13/13** - public storefront, search, 401 on the
  cart, 404 on `/internal`, sign-up, refresh rotation, address, live cart price, checkout
  (stock 145 → 143), COD payment → PAID via the outbox, cancel → stock back via the outbox,
  over-buying refused.
- `git grep -n -i jtspringproject`: no matches.

**Fixed along the way**
- The priced order was loaded without its lines, so rendering the checkout response failed once
  the transaction had closed. Found by the e2e script; the integration test now reads the lines
  after checkout returns.

**Open questions**
- None blocking.

## 2026-12-06 — Phase 6: production setup

**Done**
- `docker-compose.prod.yml`: pulls six images from ECR by tag; only nginx publishes a port;
  every secret required by name; the Postgres volume name configurable so the live host keeps
  the monolith's data through the cut-over.
- `.github/workflows/ci.yml`: a job per module chosen by path filters - a change under
  `payment-service/` tests Payment alone; `common/`, the parent POM, `.mvn/` or the Dockerfile
  test everything - then `scripts/e2e.sh` against the compose stack.
- `.github/workflows/deploy.yml`: on `main`, tests, builds and pushes six images (one ECR
  repository each), then deploys through SSM with the same OIDC role pattern as before.
- `deploy/`: `deploy.sh` creates the service databases on an existing volume, pulls, starts,
  and gates on every container's readiness plus a storefront request through nginx and the
  gateway, rolling back to the last good tag; `fetch-secrets.sh` reads the new parameters (RS256
  key, per-service database passwords, client secrets); `bootstrap-aws.sh` creates the six
  repositories, the secrets and a t3.medium; backups are `pg_dumpall` of every service database.
  `deploy/README.md` rewritten for the platform, including the cut-over steps.
- `scripts/migrate-data.sh` (written in phase 3) now covers all four services.

**Checks**
- `docker compose -f docker-compose.prod.yml up` from an empty volume, with locally built images
  under a test registry name: all eight containers healthy, the four service databases created
  by the init script, and `scripts/e2e.sh` **13/13** against it.
- Not run: the GitHub workflows and the AWS deploy. There is no GitHub remote for this repository
  yet, and the prompt forbids triggering a deploy.

**Fixed along the way**
- The shell used to write `e2e.sh` and `fetch-secrets.sh` collapsed `\` to `\`, which put a
  multi-line key into `.env` and literal newlines into `e2e.sh`; both rewritten exactly.

**Open questions**
- `migrate-data.sh` copies with `COPY` per column rather than `pg_dump --data-only` as the prompt
  describes, because `product_db` drops a column the source has and generated columns must not
  be copied (MIGRATION_NOTES 24). Same effect, ids preserved.

## 2026-12-06 — Phase 7: documentation (Part A complete)

**Done**
- `README.md` rewritten: why the shop was split and that the single application is preserved at
  tag `monolith-final`; the architecture; the checkout flow; one-command run; the schema
  management section and its trade-off; deploy and instance size; known limitations, which list
  the six bugs Part B fixes.
- `docs/adr/`: 0001 REST plus outbox instead of a broker, 0002 the RESERVING status, 0003
  `schema.sql` instead of Flyway.
- `ROADMAP.md` for the platform (the monolith's roadmap lives in its own repository; see below).
- `deploy/README.md` (phase 6), `frontend/vite.config.js` comments now describe the gateway.

**Checks**
- A fresh `git clone` of this repository, following only the README: `docker compose up --build`
  brings all eight containers to healthy, and `scripts/e2e.sh` passes **13/13** against it.

**Part A summary**: 328 tests, 0 failures; e2e green on the dev stack, the production compose
file and a fresh clone.

## 2026-12-06 — Part B: six bugs fixed, and the final state

Each bug: a failing test first (run, seen to fail), then the fix, then green; one commit each.

1. `fix(payment)` - a payment Order refuses (order cancelled while paying) is refunded through
   Razorpay and marked REFUNDED with the reason; a cash payment is marked FAILED.
   Tests: `RefusedPaymentRefundTest`; Order's side in `InternalOrderApiTest` (stays CANCELLED,
   no stock taken).
2. `fix(order)` - CREATED orders unpaid for 30 minutes (`app.orders.unpaid-expiry`) are cancelled
   and their stock returned; `FAILED -> PAID` is no longer legal. A failed Razorpay attempt
   never moved the order in this code, so nothing needed removing there.
   Tests: `CartIntegrationTest` (expiry, window), `OrderServiceTest`, `OrderStatusTransitionTest`
   (`FAILED, PAID` moved from the legal to the illegal list - an intended behaviour change).
3. `fix(payment)` - admin refunds of Razorpay payments go through the gateway first; a gateway
   failure changes nothing; cash refunds are recorded as manual. Tests: `PaymentServiceTest`.
4. `fix(payment)` - `refund.processed` writes the `payment-refunded` outbox message, once.
   Tests: `RefundWebhookTest`.
5. `fix(payment,order)` - COD payments start PENDING; `cod-confirmed` lets the order ship unpaid
   and keeps it from expiring; DELIVERED sends `cod-collected`, which marks the payment SUCCESS.
   Tests: `CashOnDeliveryTest` (whole lifecycle, never PAID), `PaymentServiceTest`, and
   `e2e.sh`'s delivery leg.
6. `fix(user)` - no admin row in `data.sql`; `AdminSeeder` creates or re-passwords the admin from
   `SEED_ADMIN_PASSWORD`, or seeds none. Tests: `AdminSeederTest`, `UserServiceIntegrationTest`;
   `UserServiceIntegrationTest` looks the admin up by name, since its id is no longer fixed at 1.

**Final checks**
- `mvn verify`: **350 tests, 0 failures** - common 21, user-service 61, product-service 98,
  payment-service 43, order-service 116, gateway 11.
- `scripts/e2e.sh` with `E2E_ADMIN_PASSWORD` against the compose stack: **16/16**, including a
  COD order shipped unpaid, delivered, and its payment then SUCCESS through the outbox. The old
  published admin password is refused (401) after the seeder re-passworded the copied admin.

**What changed from the prompt, and why** (details in MIGRATION_NOTES)
- Eight rate-limit tiers, not five: the monolith has eight (note 5).
- `/internal/orders/{id}` accepts a shopper's token as well as a service token (note 4).
- `RESERVING` counts as holding stock, so cancelling it releases (note 31); a refused
  reservation deletes the order immediately, an outage leaves it for the sweeper rather than
  retrying and deleting inline - the client already retried three times.
- Outbox columns are `destination`, `status`, `finished_at` rather than `target_service`,
  `sent_at`; 2-second backoff capped at 5 minutes, polled every second (note 29).
- `migrate-data.sh` copies with column-matched `COPY`, not `pg_dump --data-only` (phase 6).
- The issuer was renamed `shopkart` (note 35); the ArchUnit test was retired with the monolith
  (note 33).
- The repository is a separate git repository in `shopkart-microservices/` with no GitHub
  remote: the monolith's own repository was left untouched, and no tag, branch push or PR was
  made from here. The PR title and body are prepared for the owner.

**Open**
- Not yet run anywhere but this machine: the GitHub workflows and the AWS deploy.
- A cancelled COD order leaves its PENDING payment open (README, "Known limitations").

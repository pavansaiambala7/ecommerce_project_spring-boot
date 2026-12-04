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

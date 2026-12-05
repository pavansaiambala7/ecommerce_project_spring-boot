# ShopKart

An Indian marketplace - 50,000 products, hybrid semantic search, a Gemini shopping assistant,
Razorpay payments - built as four Spring Boot services behind an API gateway, with a React
storefront.

> **The single-application version is preserved at the tag `monolith-final`.** This branch
> replaces it with four services. It was split to give each part of the shop its own database,
> its own deploy and its own failure boundary: a slow embedding job or a Gemini outage can no
> longer exhaust the connection pool that checkout needs, the catalogue can be scaled on its own,
> and every boundary between the parts is an explicit, tested HTTP contract instead of a JPA
> relationship anyone could reach across.

Demo shopper: `lisa` / `765`. There is no default admin: set `SEED_ADMIN_PASSWORD` (12+
characters) and the `admin` account is created with that password at startup.

## Architecture

```
Browser ─▶ nginx :80 ── serves the built SPA, proxies /api ──▶ Gateway :8080
                                                                 │ token check, rate limits (Redis),
                                                                 │ request ids, 503 envelope
              ┌──────────────────┬──────────────────┬────────────┴─────┐
              ▼                  ▼                  ▼                  ▼
         User :8081        Product :8082       Order :8083       Payment :8084
     accounts, tokens,   catalogue, search,   carts, orders,    COD, Razorpay,
     addresses, geo      assistant, stock     lifecycle         webhook, refunds
              │                  │                  │                  │
           user_db          product_db           order_db          payment_db
                       (pgvector, pg_trgm)
                    one PostgreSQL 16 container, one login per database
     Redis: gateway rate limits, the assistant's memory
     External: Gemini (Product), Razorpay (Payment)
```

| Module | Owns | Port |
|---|---|---|
| `user-service` | sign-in, RS256 tokens and their public keys, service tokens, addresses, pincode lookup | 8081 |
| `product-service` | catalogue, CSV import, embeddings, hybrid search, suggestions, stock reservations, assistant | 8082 |
| `order-service` | carts, checkout, orders and their status rules | 8083 |
| `payment-service` | cash on delivery, Razorpay, the signed webhook, refunds | 8084 |
| `gateway` | the only public entry point: routing, token check, eight rate-limit tiers, CORS | 8080 |
| `common` | response envelope, error handling, request ids, security handlers, HTTP clients, the outbox | - |

Services talk REST only. Reads and reservations are direct calls with a two-second timeout,
retries on outages (never on a 4xx) and a circuit breaker per provider. Things that must happen
but need no answer - "the payment succeeded", "give this stock back" - go through a
**transactional outbox**: a row written in the same transaction as the change, delivered over
HTTP by a relay that retries until the receiver answers ([ADR 1](docs/adr/0001-rest-and-outbox.md)).

Only User holds the token signing key. Every other service, and the gateway, verifies tokens
against the public keys User publishes at `/.well-known/jwks.json`. Service-to-service endpoints
live under `/internal/**`, need a five-minute service token, and have no route in the gateway.

## Checkout

```
Order                               Product                       Payment
 │ address from User (404 if not yours)
 │ save order RESERVING ── commit
 │ POST /internal/reservations ───▶ lock rows in id order,
 │   (keyed by order id)            all lines or none
 │ ◀── unit prices, names ────────  record the reservation
 │ price lines, CREATED, clear cart ── commit
 │
 │   409 short stock: delete the order, answer 409
 │   outage: leave it RESERVING; a sweeper cancels it after
 │           two minutes and releases the stock via the outbox
 │
 │ ◀───────────────────────────────────────────── outbox: payment-succeeded (PAID)
 │ cancel / refund: outbox ────────▶ release reservation
```

Why the extra status: holding a database transaction open across a call to another service
ties up a connection and row locks for as long as that service takes ([ADR 2](docs/adr/0002-reserving-status.md)).

## Run it

Needs Docker. One command:

```bash
docker compose up --build
```

Then open http://localhost. The first build takes a few minutes (six images). Optional
environment: `GEMINI_API_KEY` turns on semantic search and the assistant; `RAZORPAY_KEY_ID`,
`RAZORPAY_KEY_SECRET` and `RAZORPAY_WEBHOOK_SECRET` turn on online payment. Without them the
store runs with keyword search and cash on delivery.

Check a running stack end to end:

```bash
scripts/e2e.sh http://localhost
```

Frontend development: `docker compose up` publishes the gateway on :8080, which the Vite dev
server proxies to - `cd frontend && npm install && npm run dev`, then http://localhost:3000.

Tests (Docker needed for Testcontainers): `./mvnw verify`, or one service with
`./mvnw -pl order-service -am verify`.

## Schema management

There is no Flyway. Each service has a `schema.sql` describing its **final** schema and a
`data.sql` with its seed data, both idempotent (`CREATE ... IF NOT EXISTS`,
`INSERT ... ON CONFLICT DO NOTHING`), run on every start before Hibernate validates the entities
against them (`spring.sql.init.mode=always`, `ddl-auto=validate`). A drift between an entity and
its table fails startup, and Testcontainers runs the same files.

The trade-off: there is no version history of schema changes, and changing a column of a live
table means writing an idempotent `ALTER ... IF NOT EXISTS` by hand into `schema.sql`. For four
small schemas owned by one team that is simpler than versioned migrations per service
([ADR 3](docs/adr/0003-schema-sql-instead-of-flyway.md)). Moving the monolith's data into the
service databases is a one-off: `scripts/migrate-data.sh`.

## Deploy

GitHub Actions tests only the modules a change touches, then on `main` builds six images, pushes
them to ECR and deploys to one EC2 instance through Systems Manager, gated on every service's
readiness with automatic rollback. **The platform needs a t3.medium (4 GB)**: the t3.small
(2 GB) the single application ran on cannot hold five JVMs plus PostgreSQL and Redis. Setup and
the cut-over from the monolith: [deploy/README.md](deploy/README.md).

## Known limitations

- Served over plain HTTP, so browsers call it "Not secure" and the geolocation used at checkout
  is unavailable.
- One instance runs everything: the services are separately deployable images, but they share
  one host and one PostgreSQL container.
- A cancelled cash-on-delivery order leaves its payment `PENDING`: no money moved, but the
  payment record is not closed.
- Refunds of cash-on-delivery orders are recorded, not made: someone hands the cash back.
- The outbox relay holds its database transaction while it posts a batch (at most twenty
  messages, two seconds each); fine at this volume, worth revisiting under load.
- The six bugs carried over from the monolith are fixed: a payment for an order cancelled
  meanwhile is refunded; unpaid orders expire after 30 minutes and return their stock; an admin
  refund goes through Razorpay; the refund webhook tells Order; cash on delivery is paid on
  delivery; and the admin account exists only with a configured password.

## More

- [MIGRATION_NOTES.md](MIGRATION_NOTES.md): where every class and table went, and every place the
  code disagreed with the plan.
- [PROGRESS.md](PROGRESS.md): what each phase did, its test counts and checks.
- [ROADMAP.md](ROADMAP.md): what comes next.

# Migration notes

Written before any code, from a full read of the monolith at commit `fd89ed4`
(`reference-monolith/`). The schema facts below were not reconstructed by reading
the migrations: all sixteen were applied to an empty `pgvector/pgvector:pg16`
database with the Flyway CLI and the result was dumped with `pg_dump`. That dump
is the authority for every `schema.sql` and `data.sql`.

## 1. Where every class goes

Paths are relative to the monolith's root package (tag `monolith-final`).

### User service
| Package | Classes |
|---|---|
| `controller.api` | `AuthApiController`, `UserApiController`, `AddressApiController`, `GeoApiController` |
| `security` | `AuthService`, `JwtService` (HS256 → RS256), `JwtProperties`, `AppUserDetails`, `AppUserDetailsService`, `JwtAuthenticationFilter` (replaced by the resource-server filter) |
| `services` | `userService`, `AddressService` |
| `geo` | `GeoService` |
| `models` | `User`, `Address`, `RefreshToken` |
| `dao` | `userDao`, `AddressDao`, `RefreshTokenDao` |
| `configuration` | `PasswordEncoderConfig` |
| `dto.request` | `LoginRequest`, `RegisterRequest`, `RefreshRequest`, `UserUpdateRequest`, `AddressRequest` |
| `dto.response` | `TokenResponse`, `UserResponse`, `AddressResponse` |

### Product service
| Package | Classes |
|---|---|
| `controller.api` | `ProductApiController`, `CategoryApiController`, `SearchApiController`, `StorefrontApiController`, `AdminCatalogueApiController`, `ChatApiController` |
| `services` | `productService`, `categoryService` |
| `catalogue` | `CatalogueImportService`, `StorefrontService`, `SuggestionService` |
| `ai.service` | `CatalogueSearchService`, `EmbeddingService`, `EmbeddingJobService`, `CustomerSupportAgent` |
| `ai.config` | `GeminiConfig`, `FallbackChatModel` |
| `models` | `Product`, `Category` |
| `dao` | `productDao`, `categoryDao` |
| `dto` | `ChatRequest`, `ChatResponse` |
| `dto.request` | `CatalogueQuery`, `CategoryRequest`, `ProductRequest` |
| `dto.response` | `ProductResponse`, `CategoryResponse`, `CategoryTreeResponse`, `FacetResponse`, `StorefrontHomeResponse`, `SuggestionResponse` |

### Order service
| Package | Classes |
|---|---|
| `controller.api` | `CartApiController`, `OrderApiController` |
| `services` | `cartService`, `OrderService` |
| `idempotency` | `IdempotencyService` |
| `models` | `Cart`, `CartProduct`, `CartProductId`, `Order`, `OrderItem`, `ShippingAddress` |
| `dao` | `cartDao`, `cartProductDao`, `OrderDao` |
| `dto.request` | `CartItemRequest`, `CartQuantityRequest`, `CheckoutRequest`, `OrderRequest` |
| `dto.response` | `CartResponse`, `OrderResponse`, `OrderItemResponse`, and its **own copy** of `AddressResponse` (see 5.9) |

### Payment service
| Package | Classes |
|---|---|
| `controller.api` | `PaymentApiController`, `RazorpayApiController` |
| `services` | `PaymentService` |
| `payment` | `RazorpayGateway`, `RazorpayPaymentService`, `RazorpayProperties`, `RazorpayWebhookService` |
| `models` | `Payment` |
| `dao` | `PaymentDao` |
| `dto.request` | `PaymentRequest`, `RazorpayConfirmRequest` |
| `dto.response` | `PaymentResponse` |

### common
`dto.ApiResponse`; `exception.BusinessRuleException`, `ResourceNotFoundException`,
`ServiceUnavailableException`, `GlobalApiExceptionHandler`; `observability.RequestCorrelationFilter`,
`ObservabilityConfig`, `ServiceTimingAspect`; `security.ApiErrorWriter`,
`RestAuthenticationEntryPoint`, `RestAccessDeniedHandler`; and the new outbox relay.

### Gateway (replaces, then deleted from the services)
`ratelimit.RateLimitConfig`, `RateLimitFilter`, `RateLimitProperties`, `RateLimitService`,
`exception.RateLimitExceededException` (and its handler method in `GlobalApiExceptionHandler`),
`configuration.CorsConfig`, `CorsProperties`.

### Deleted
`controller.SpaForwardController` (nginx serves client routes), `configuration.SecurityConfiguration`
(split into one chain per service), the monolith's application class (one application class per service).

## 2. Where every table goes

| Table / view | Service | Notes |
|---|---|---|
| `customer` | User | |
| `refresh_tokens` | User | FK to `customer` kept, `ON DELETE CASCADE` |
| `address` | User | FK to `customer` kept; partial unique index `uq_address_one_default_per_customer` |
| `product` | Product | `search_vector` and `discount_percent` are `GENERATED ALWAYS … STORED` |
| `category` | Product | self-referencing `parent_id` FK kept |
| `search_term` | Product | materialized view; see 5.6 |
| `stock_reservation` | Product | **new** |
| `cart`, `cart_product` | Order | |
| `orders`, `order_items` | Order | `order_items → orders` FK kept, `ON DELETE CASCADE` |
| `idempotent_request` | Order | |
| `outbox` | Order, Payment | **new**, one per database |
| `payments`, `razorpay_webhook_event` | Payment | |
| `rate_limit_bucket` | — | dropped; rate limiting moves to the gateway on Redis |
| `product_embeddings` | — | already dropped by V9; nothing to move |

Final seed state from the dump: 2 users (`admin` id 1, `lisa` id 2), 34 categories, 96 products,
294 rows in `search_term`, every other table empty.

## 3. Cross-service relationships found

### JPA relationships
| Entity | Mapping today | Becomes |
|---|---|---|
| `Cart.customer` | `@OneToOne User` | `int customerId`, unique |
| `CartProduct.product` | `@ManyToOne Product`, `@MapsId("productId")` | the `productId` already inside `CartProductId`; the association is removed |
| `Order.customer` | `@ManyToOne User` | `int customerId` |
| `OrderItem.product` | `@ManyToOne Product` | `int productId` + snapshot `product_name`, `image_url` |
| `Payment.order` | `@OneToOne Order` | `int orderId` (unique) + `int customerId` |
| `Product.customer` | `@ManyToOne User`, `@JsonIgnore` | **dropped**: nothing reads it, and the dump shows it NULL on all 96 seed products |

### Database foreign keys that cross services (all dropped)
`cart.customer_id → customer`, `cart_product.product_id → product`,
`idempotent_request.customer_id → customer`, `order_items.product_id → product`,
`orders.customer_id → customer`, `payments.order_id → orders`, `product.customer_id → customer`.
Each already has a covering index except `order_items.product_id`, which gets
`idx_order_items_product`.

### Code dependencies (from the import graph)
| Caller | Reaches into | Replaced by |
|---|---|---|
| `cartService` | `productService`, `userService`, `AddressService` | `/internal/products`, `/internal/users/{id}/addresses/{id}` |
| `OrderService.createOrder` | `productDao.findWithLockById` (row lock) | `POST /internal/reservations` |
| `OrderService.restoreStock` | `productDao` | release-stock outbox row |
| `OrderApiController` | `Product`, `AddressService` | as for `cartService` |
| `PaymentService`, `RazorpayPaymentService` | `OrderDao`, `Order` | `GET /internal/orders/{id}` + outbox |
| `CustomerSupportAgent` | `OrderService.getOrderById` | `GET /internal/orders/{id}` with the caller's token |
| every controller | `AppUserDetails` | principal built from the JWT |

## 4. Response shapes that depend on another service

- `OrderResponse.customerUsername` is read through the `Order → User` join. Order resolves it
  from User's `GET /internal/users?ids=`, batched per response list.
- `OrderItemResponse.productName` today reads the **current** product name. After the split it
  reads the `product_name` snapshot, i.e. the name at the time of ordering. A renamed product
  therefore no longer renames old orders. This follows from the spec's snapshot columns and is
  arguably more correct, but it is a change.
- `CartResponse.Item` needs live name, image, price and stock: `GET /internal/products?ids=`.
- `PaymentResponse.orderId` reads `payment.order.id`; it becomes the `order_id` column.

## 5. Where the code disagrees with the prompt, and what I did

1. **Two order-creation paths, not one.** Besides `POST /api/cart/checkout`, `POST /api/orders`
   creates an order straight from a list of items (address optional) and also decrements stock.
   The prompt describes the `RESERVING` flow only for checkout. Both paths will use it, because
   Order no longer has product rows to lock.

2. **`payment-succeeded` is not a parity port.** The monolith's `RazorpayPaymentService.settle()`
   sets `PAID` directly. Section 6 says the internal endpoint moves the order *through
   `canTransitionTo`* and answers 409. I follow section 6, because Part B bug 1 is built on that
   409. Consequence during Part A: a payment for an already-cancelled order leaves the order
   `CANCELLED` (and keeps the money until bug 1 is fixed), where the monolith re-activated it.

3. **`payment-refunded` must bypass `canTransitionTo`.** `PaymentService.refundPayment` sets
   `REFUNDED` directly and deliberately covers `SHIPPED` and `DELIVERED` orders, which
   `canTransitionTo` forbids. Routing the refund through the state machine would turn every
   post-dispatch refund into a 409, so the handler keeps the monolith's direct move.

4. **`/internal/orders/{id}` cannot require only `SCOPE_internal`.** Section 5.6 requires that scope
   on every `/internal/**` endpoint, but 5.7 has the chat call this one with the *user's* token,
   which has no such scope. This endpoint accepts either: a service token sees any order; a user
   token sees only that user's orders, which is the ownership check 5.7 asks for. The agent keeps
   its own check as well. The response also gains `itemCount`, because the agent's context
   includes `Items=<n>` and the listed fields omit it.

5. **Rate limits: the monolith has eight tiers, the prompt lists five.** It says "same limits as
   the monolith" and then omits `suggest` 240/min, `geo` 20/min and `webhook` 600/min, which would
   otherwise fall to 100/min — throttling typeahead, loosening the paid geo lookup fivefold, and
   risking 429s on Razorpay's retry bursts. I port all eight. The `auth` tier's legacy JSP paths
   (`/userloginvalidate`, `/admin/loginvalidate`, `/newuserregister`) are dropped; nothing serves
   them.

6. **`search_term` needs an initial refresh.** The view is created `WITH NO DATA`, and
   `SuggestionService` refreshes it with `REFRESH … CONCURRENTLY` — which fails on a
   never-populated view — after a 15-minute initial delay. A migration did the first refresh.
   `schema.sql` creates the view `WITH DATA` so it is always populated, and `data.sql` refreshes
   it concurrently after seeding.

7. **Tokens are trusted until expiry.** The monolith's filter re-loads the user from the database
   on every request, so a deleted or demoted account loses access immediately. Verify-only
   resource servers trust the token until it expires (15 minutes). This is inherent in section 5.3.

8. **`RESERVING` must not be requestable.** `PATCH /api/orders/{id}/status` binds the enum straight
   from a query parameter, so `canTransitionTo(x, RESERVING)` is false for every `x`.

9. **`AddressResponse` is needed by two services.** User returns it for the address book; Order
   embeds it as `OrderResponse.shippingAddress`. Each keeps its own copy rather than sharing a
   domain class through `common`.

10. **Same-status updates must stay no-ops.** `payment-succeeded` is keyed by payment id; a repeat
    for an order that is already `PAID` returns success rather than 409, matching the monolith's
    idempotent `settle()`.

11. **Frontend needs no changes at all.** The Vite dev proxy already targets `http://localhost:8080`,
    which is where the gateway listens, and every request uses a relative `/api` path. The nginx
    image builds with `vite build --outDir dist`, so `vite.config.js` is untouched.

## 6. Smaller facts the port relies on

- JWT claims are `sub` (user id), `username` and a single `role` (`ROLE_ADMIN` or `ROLE_NORMAL`).
  Authorities are derived, not copied: admin → `ROLE_ADMIN` + `ROLE_USER`, anyone else →
  `ROLE_USER`. Resource servers must apply the same mapping.
- `@PreAuthorize` rules use `principal.id`, so the token-built principal must expose `getId()`.
- Seed passwords are BCrypt `$2b$10$`.
- Caffeine stays in `StorefrontService` and `GeoService` (local caches) and leaves the chat and the
  rate limiter.
- The categories' `parent_id` points at rows with *higher* ids (V14 added the parents later), so
  `data.sql` inserts top-level categories first.

## 7. Found while drawing the boundaries (phase 1)

12. **Payment needs idempotency too.** The prompt assigns `IdempotencyService` and
    `idempotent_request` to Order, but `PaymentApiController` also accepts an `Idempotency-Key`
    and called Order's service directly. The service holds nothing domain-specific - JDBC,
    Jackson and a response envelope - so it moved to `common`, and each service that uses it
    (Order, Payment) keeps its own `idempotent_request` table in its own database.

13. **A dead query reached across the boundary.** `cartProductDao.getProductByCartID` selected
    Product entities from Order's repository. It had no callers; it is deleted.

14. **String-typed paths hid three more couplings.** Two `@EntityGraph`s on `OrderDao` named
    `customer` and `items.product`, and one on `cartDao` named `items.product.category`. They are
    strings, so neither the compiler nor ArchUnit sees them; Hibernate rejects them at startup. A
    derived query, `findByCartIdAndProductId`, likewise reached the product id through the
    removed association and is now written out. Native SQL was scanned for the same thing and is
    clean: no module's SQL names another module's table.

## 8. Found while extracting User (phase 2)

15. **User keeps loading the account per request; the others cannot.** Note 7 above is narrower
    than it looked: User owns the accounts, so its own token converter still loads the user by id,
    and a deleted account's token stops working there at once, as before. The other services take
    the token's word for its remaining fifteen minutes.

16. **`GET /api/users/me` is admin-only, and stays so.** The monolith's rule
    `GET /api/users/*` → `ADMIN` also matches `/me`, so the "own profile" endpoint has only ever
    answered administrators. The storefront never calls it. Carried over unchanged; it is a parity
    port, not a fix.

17. **Rate-limit keys: the prompt says user id or IP, the monolith used IP only.** The monolith's
    limiter ran before authentication and keyed every bucket on the client address. The gateway
    checks the token first, so I follow the prompt: a valid token buckets by user id, anything else
    by address (X-Forwarded-For only when trusted, as before). Every tier keeps its limit; only who
    shares a bucket changes - a signed-in shopper is no longer throttled by others behind the same
    NAT, and no longer escapes a limit by changing networks.

18. **Routes sharing a tier must share a bucket.** Spring Cloud Gateway's Redis limiter keys
    buckets by the resolved key alone, and the general `api` tier now spans four routes. The key
    resolver prefixes the tier from route metadata, so a caller has one 100/min budget across all
    services, as in the monolith, rather than 100/min per service.

19. **429s and limit headers are rewritten to the monolith's shape.** The gateway's limiter
    answers an empty 429 and reports tokens. A response filter writes the envelope with the
    monolith's message, `Retry-After`, and `X-RateLimit-Limit`/`-Remaining` in requests.

20. **CORS moved to the gateway.** With the gateway the only thing a browser talks to, the
    monolith's `CorsConfig` is replaced by the same policy at the gateway (same origins variable,
    methods, allowed and exposed headers). `X-Request-Id` is added to the exposed headers.

21. **`JWT_SECRET` is replaced by `JWT_PRIVATE_KEY`.** RS256 needs a key pair; User refuses to
    start without one, as the monolith refused without a secret. Local compose may opt into a
    throwaway key with `JWT_EPHEMERAL_KEY=true` (every restart then signs everyone out); production
    compose will not set it. Existing HS256 tokens stop verifying at cut-over, so shoppers sign in
    again once - access tokens lasted fifteen minutes anyway, but refresh tokens survive, since
    they are opaque and copied with the `refresh_tokens` table.

22. **The monolith's database keeps the user tables.** `schema.sql` no longer creates `customer`,
    `refresh_tokens` or `address`, and does not drop them either: an existing database keeps them
    until `scripts/migrate-data.sh` (phase 6) has copied them into `user_db`. `rate_limit_bucket`
    is likewise no longer created.

## 9. Found while extracting Product (phase 3)

23. **The monolith's upgrade backfills had to leave its schema.sql.** Two of them read or wrote
    Product's tables (order-line name/photo from `product`, reservations for orders that predate
    them). With `product` gone from the monolith's schema they would fail on a fresh database, so
    the whole boundary upgrade moved to `scripts/migrate/legacy-upgrade.sql`, which
    `scripts/migrate-data.sh` runs against the monolith's database before copying. The services'
    schema files describe only their own tables.

24. **`product.customer_id` is not carried into `product_db`.** It has been unmapped since phase 1
    and was never set by anything still running. The copy takes the columns both sides have, so
    an old database's values are simply left behind.

25. **Chat memory moved to Redis, and the session cap became Redis's memory cap.** The Caffeine
    cache held at most 10,000 sessions, each forgotten an hour after last use. Redis keeps the
    hour (a TTL renewed on every turn); the count cap is replaced by `maxmemory` with
    `volatile-ttl` eviction. If Redis is down the assistant answers without history instead of
    failing.

26. **A shopper's token did not survive authentication.** The verified token was kept as the
    credentials of a `UsernamePasswordAuthenticationToken`, and Spring Security erases those once
    authentication succeeds, so the assistant had nothing to pass on to Order. Found by the
    end-to-end check, not the tests (which set the security context by hand). The caller is now a
    `VerifiedTokenAuthentication`, which keeps the token; a filter-chain test covers it.

27. **The stock races moved with the stock.** `OrderConcurrencyTest` raced `createOrder`; Order no
    longer touches product rows, so the races now run against `POST /internal/reservations` over
    HTTP, as Order calls it (`ReservationConcurrencyTest`). The one Order-side guarantee - a refused
    reservation rolls the order back - stayed in Order's tests.

## 10. Found while extracting Payment (phase 4)

28. **Order's answer to a payment now arrives after the payment commits.** In the monolith
    `settle()` called Order inside its own transaction and logged a refusal there. Through the
    outbox the payment commits first and the relay delivers afterwards, so a refusal (409) comes
    back to `PaymentOutcomes`, which logs the same warning. Behaviour is otherwise unchanged: the
    money is still not returned (Part B, bug 1).

29. **The outbox lives in common, its table in each sender's database.** `Outbox.send` must run
    inside the sender's transaction (it refuses otherwise). The relay polls every second, takes
    due rows with `FOR UPDATE SKIP LOCKED`, and posts them as the sending service. 2xx →
    DELIVERED; 409 → REFUSED, reported, never retried; other 4xx → DEAD for a person to inspect;
    5xx and timeouts → retried with a backoff doubling from 2 s to 5 min, without limit. The DDL
    is `common/src/main/resources/shopkart/outbox-schema.sql`, added to a sender's
    `spring.sql.init.schema-locations`.

30. **`idempotent_request` is split by endpoint.** It held replay records for both Order and
    Payment; `migrate-data.sh` sends rows whose endpoint starts with `/api/payments` to
    `payment_db` and the rest to `order_db`.

## 11. Found while extracting Order (phase 5)

31. **Checkout commits in three steps around the call to Product.** The monolith held one
    transaction across the stock check. Holding a database transaction (and its connection and
    row locks) open across an HTTP call is what the `RESERVING` status avoids: the order is saved
    as `RESERVING`, stock is reserved with no transaction open, then a second transaction prices
    the lines and moves it to `CREATED`. A refusal (409/404) deletes the order again, so a
    short-stock checkout still leaves nothing behind. An outage leaves it `RESERVING` and answers
    503; the sweeper (every minute) cancels orders `RESERVING` for over two minutes and releases
    their stock. `RESERVING` counts as holding stock for release purposes - releasing a
    reservation that was never made is a no-op, and it also stops a late one taking anything.

32. **Releases go through the outbox; reservations do not.** A reservation needs its answer
    before the shopper can be told anything, so it is a direct, retryable call. A release needs
    no answer and must not be lost, so cancellation, refund and the sweeper write it to Order's
    outbox in their own transaction.

33. **The monolith is gone; so is the ArchUnit test.** `ModuleBoundaryTest` guarded boundaries
    inside one process. With each module in its own Maven module, another module's classes are
    not on the classpath at all, so the compiler now enforces what the test did.

34. **`checkout` is no longer one transaction.** The cart is read, the order created (in its own
    steps) and the cart emptied in a final transaction. If that last step fails the order stands
    and the cart still holds its lines; the shopper sees their order and can clear the cart. The
    reverse - an emptied cart and no order - cannot happen.

35. **The token issuer is renamed `shopkart`.** It kept the monolith's issuer value so that
    old tokens would keep verifying, but the switch to RS256 in phase 2 already ended that, and
    phase 5 requires the old package name to be gone. Nothing outside the services reads it.

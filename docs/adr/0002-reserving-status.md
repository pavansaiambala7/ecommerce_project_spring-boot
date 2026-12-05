# 2. A RESERVING status for orders whose stock is not yet confirmed

Date: 2026-12-06. Status: accepted.

## Context

In the monolith, checkout was one transaction: save the order, lock the product rows, check and
decrement stock, commit. After the split, the stock lives in Product's database, so checkout
includes an HTTP call. Keeping one Order transaction open across that call would hold a
connection and the order's row lock for as long as Product takes - seconds, under an outage - and
a crash in between would leave nobody knowing whether stock was taken.

The reservation is keyed by the order id, so the order must exist before Product is asked.

## Decision

Checkout commits in three steps:

1. Save the order as `RESERVING` and commit.
2. Call `POST /internal/reservations` with no transaction open. Product takes stock for every
   line or none, and is idempotent by reservation id.
3. In a new transaction, price the lines from Product's snapshot, set `CREATED`, clear the cart.

If Product refuses (409 short stock, 404 unknown product) the order is deleted, so a failed
checkout leaves nothing behind, as before. If Product cannot be reached, the order stays
`RESERVING` and the shopper gets 503. A sweeper runs every minute and cancels orders `RESERVING`
for more than two minutes, releasing their reservation through the outbox; a release also stops a
late reservation for the same order from taking anything.

`RESERVING` can never be requested through the status endpoint and is not payable.

## Consequences

- No database transaction spans a remote call.
- A crash at any point leaves a state the sweeper resolves: nothing reserved, or reserved and
  released.
- Shoppers may briefly see a `RESERVING` order in their history; it becomes `CREATED` within the
  request in the normal case, or `CANCELLED` within three minutes otherwise.

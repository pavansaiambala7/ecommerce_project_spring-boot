# 1. REST plus a transactional outbox instead of a message broker

Date: 2026-12-05. Status: accepted.

## Context

Four services must tell each other things: Order asks Product for stock, Payment tells Order a
payment succeeded or was refunded, Order tells Product to give stock back. Some of these need an
answer before the shopper can be told anything; others only need to happen, eventually, exactly
once in effect.

A broker (Kafka, RabbitMQ) is the usual tool for the second kind. It is also one more stateful
system to run, secure, back up and size, on a single 4 GB host that already holds five JVMs,
PostgreSQL and Redis.

## Decision

- **Calls that need an answer are synchronous REST**: `@HttpExchange` clients with a two-second
  timeout, up to three retries with backoff on 5xx and timeouts only, and a circuit breaker per
  provider. Writes among them are keyed (a reservation by its order id), so a retry is safe.
- **Messages that need no answer go through a transactional outbox** in the sender's own
  database: a row written in the same transaction as the change it announces, and a relay in
  `common` that posts due rows over HTTP as the sending service. 2xx marks it delivered; 409 is an
  answer, recorded and reported to the sender, never retried; other 4xx park it for a person;
  outages back off from 2 seconds to 5 minutes, without limit.
- Every receiver is idempotent, because a message whose answer was lost is sent again.

## Consequences

- A message exists exactly when its change committed: no payment without Order hearing of it,
  no notice of a payment that rolled back.
- No broker to operate. The outbox table is backed up with the database it belongs to.
- Delivery is at-least-once and its latency is the relay's poll interval (one second).
- Each sender polls its own table; at this volume that costs nothing, at much higher volume a
  broker (or logical decoding) would replace the poll.

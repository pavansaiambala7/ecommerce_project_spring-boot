# Roadmap

What comes next for the platform, roughly in order.

1. **Fix the six bugs carried over from the monolith** (README, "Known limitations"), each
   test-first.
2. **HTTPS.** A domain and a certificate in front of nginx; geolocation at checkout needs it.
3. **Contract tests in CI.** Each `@HttpExchange` client is tested against a stub and each internal
   endpoint on its own; publishing the stubs from the provider's tests would let a breaking
   change fail the provider's build instead of a deploy.
4. **Tracing.** Request ids already cross every service; OpenTelemetry spans would show where a
   slow request spent its time.
5. **Managed PostgreSQL.** One RDS instance with the four databases would take backups and
   failover off the app host.
6. **Search on its own.** Embedding and the catalogue import are the heaviest work Product does;
   moving them to a worker would keep the storefront's latency flat during an import.

Not planned: Kubernetes. One host under Compose is enough for this traffic, and every service is
already a separate image that could move when that changes.

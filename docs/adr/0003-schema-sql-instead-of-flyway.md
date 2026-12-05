# 3. schema.sql and data.sql instead of Flyway

Date: 2026-12-04. Status: accepted.

## Context

There are four small databases, one per service, owned by one team, whose shapes are known and
change rarely. Versioned migrations per service would add four histories to maintain for little
benefit at this size.

## Decision

Each service has a `schema.sql` with its final schema and a `data.sql` with its seed data, both
idempotent, run on every start before Hibernate validates the entities (`spring.sql.init.mode=always`,
`continue-on-error=false`, `ddl-auto=validate`, no deferred initialisation). Each file is
checked by running it twice against an empty database: the second run must change nothing.

## Consequences

- One readable file per service says what its database looks like.
- An entity that drifts from its table fails startup, in tests and in production alike.
- There is no record of which change ran when. A change to a live table's column must be written
  by hand as an idempotent statement (`ALTER TABLE ... ADD COLUMN IF NOT EXISTS`, a guarded
  backfill) and stays in `schema.sql` for good. Destructive changes need the same care and cannot
  be expressed as "run once".
- When a schema starts changing often, or two people change one concurrently, versioned
  migrations should come back - per service.

# 3. schema.sql and data.sql instead of Flyway

Date: 2026-12-04. Status: accepted.

## Context

The monolith had sixteen Flyway migrations over one database. Splitting it gives four databases
whose final shapes are known, and none of whose history matters to a fresh deploy: carrying the
migrations would mean four partial, rewritten histories that never ran in that form.

## Decision

Each service has a `schema.sql` with its final schema and a `data.sql` with its seed data, both
idempotent, run on every start before Hibernate validates the entities (`spring.sql.init.mode=always`,
`continue-on-error=false`, `ddl-auto=validate`, no deferred initialisation). The final schema was
derived by applying all sixteen migrations to an empty database and dumping the result, then
checked by running both files twice against an empty database and comparing.

Moving an existing database to the new shape is a separate, one-off step: `scripts/migrate-data.sh`,
with the boundary changes in `scripts/migrate/legacy-upgrade.sql`.

## Consequences

- One readable file per service says what its database looks like.
- An entity that drifts from its table fails startup, in tests and in production alike.
- There is no record of which change ran when. A change to a live table's column must be written
  by hand as an idempotent statement (`ALTER TABLE ... ADD COLUMN IF NOT EXISTS`, a guarded
  backfill) and stays in `schema.sql` for good. Destructive changes need the same care and cannot
  be expressed as "run once".
- When a schema starts changing often, or two people change one concurrently, versioned
  migrations should come back - per service.

#!/usr/bin/env bash
# Copies the monolith's data into the four service databases, once, at cut-over.
#
#   CONFIRM=replace scripts/migrate-data.sh [user] [product] [order] [payment]
#
# With no service named, all four. Each target table is EMPTIED and refilled from
# the monolith's database, so this is for the cut-over itself - run it after the
# services have started once (their schema.sql creates the tables) and before
# traffic reaches them. It refuses to run without CONFIRM=replace.
#
# Steps:
#   1. scripts/migrate/legacy-upgrade.sql brings the monolith's database to the
#      shape the copy expects (order-line snapshots, payment owners, stock
#      reservations). Idempotent; a no-op on a database that is already current.
#   2. Per table, the columns the target has and the source also has are copied
#      with COPY, except generated columns, which the target computes itself.
#   3. Every serial sequence is moved past the copied ids; Product's suggestion
#      view is refreshed.
#
# Talks to Postgres through $PSQL, which defaults to the compose service. On a
# host with psql and superuser credentials in PG* variables: PSQL="psql".
set -euo pipefail

PSQL="${PSQL:-docker compose exec -T postgres psql -U postgres}"
SOURCE_DB="${SOURCE_DB:-ecommjava}"
HERE="$(cd "$(dirname "$0")" && pwd)"

if [[ "${CONFIRM:-}" != "replace" ]]; then
  echo "This empties the service tables and refills them from $SOURCE_DB." >&2
  echo "Run again with CONFIRM=replace to proceed." >&2
  exit 1
fi

# service -> database and "table[:where clause]" entries, parents before children.
declare -A DATABASE=([user]=user_db [product]=product_db [order]=order_db [payment]=payment_db)
declare -A TABLES=(
  [user]="customer refresh_tokens address"
  [product]="category product stock_reservation"
  [order]="cart cart_product orders order_items idempotent_request:endpoint!~'^/api/payments'"
  [payment]="payments razorpay_webhook_event idempotent_request:endpoint~'^/api/payments'"
)

services=("$@")
[[ ${#services[@]} -eq 0 ]] && services=(user product order payment)

sql() { $PSQL -v ON_ERROR_STOP=1 -X -q -tA -d "$1" -c "$2"; }

echo "==> Bringing $SOURCE_DB to the shape the copy expects"
$PSQL -v ON_ERROR_STOP=1 -X -q -d "$SOURCE_DB" -f - < "$HERE/migrate/legacy-upgrade.sql"

for service in "${services[@]}"; do
  target="${DATABASE[$service]:?unknown service $service}"
  echo "==> $service -> $target"
  entries=(${TABLES[$service]})

  # Children first when emptying, so foreign keys never block.
  for (( i=${#entries[@]}-1; i>=0; i-- )); do
    table="${entries[$i]%%:*}"
    sql "$target" "TRUNCATE TABLE $table RESTART IDENTITY CASCADE"
  done

  for entry in "${entries[@]}"; do
    table="${entry%%:*}"
    where=""; [[ "$entry" == *:* ]] && where="WHERE ${entry#*:}"
    query="SELECT string_agg(quote_ident(column_name), ',' ORDER BY ordinal_position)
             FROM information_schema.columns
            WHERE table_schema = 'public' AND table_name = '$table' AND is_generated = 'NEVER'"
    target_cols="$(sql "$target" "$query")"
    source_cols="$(sql "$SOURCE_DB" "$query")"
    # Keep the target's order, drop what the source lacks (e.g. product.customer_id
    # exists only in the source and is never in the target list).
    cols="$(comm -12 <(tr ',' '\n' <<<"$target_cols" | sort) <(tr ',' '\n' <<<"$source_cols" | sort) \
            | grep -Fxf - <(tr ',' '\n' <<<"$target_cols") | paste -sd, -)"
    $PSQL -X -q -d "$SOURCE_DB" -c "\\copy (SELECT $cols FROM $table $where) TO STDOUT" \
      | $PSQL -v ON_ERROR_STOP=1 -X -q -d "$target" -c "\\copy $table ($cols) FROM STDIN"
    echo "    $table: $(sql "$target" "SELECT count(*) FROM $table") rows"
  done

  # Every serial column's sequence past the highest copied id.
  sql "$target" "
    SELECT setval(pg_get_serial_sequence(quote_ident(c.table_name), c.column_name),
                  GREATEST((xpath('/row/m/text()',
                    query_to_xml(format('SELECT max(%I) AS m FROM %I', c.column_name, c.table_name),
                                 false, true, '')))[1]::text::bigint, 1))
      FROM information_schema.columns c
     WHERE c.table_schema = 'public' AND c.column_default LIKE 'nextval(%'" > /dev/null

  if [[ "$service" == "product" ]]; then
    sql "$target" "REFRESH MATERIALIZED VIEW search_term"
  fi
done

echo "==> Done. Restart the services so caches start from the copied data."

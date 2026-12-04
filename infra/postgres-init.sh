#!/bin/bash
# Mounted into /docker-entrypoint-initdb.d, which the postgres image runs once
# against an empty volume. postgres-init.sql is mounted elsewhere: placed in
# initdb.d directly it would run without the password variables and fail.
set -euo pipefail
psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname postgres \
  -v user_db_password="${USER_DB_PASSWORD:?USER_DB_PASSWORD must be set}" \
  -v product_db_password="${PRODUCT_DB_PASSWORD:?PRODUCT_DB_PASSWORD must be set}" \
  -v order_db_password="${ORDER_DB_PASSWORD:?ORDER_DB_PASSWORD must be set}" \
  -v payment_db_password="${PAYMENT_DB_PASSWORD:?PAYMENT_DB_PASSWORD must be set}" \
  -f /infra/postgres-init.sql

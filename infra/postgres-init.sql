-- Creates one database and one login per service, each login confined to its
-- own database. Run once by postgres-init.sh on an empty data volume; the
-- passwords arrive as psql variables from the environment.
--
-- Ownership is what grants each service the right to create its tables, and
-- revoking CONNECT from PUBLIC is what stops one service's login from opening
-- another service's database at all.

CREATE ROLE user_svc    LOGIN PASSWORD :'user_db_password';
CREATE ROLE product_svc LOGIN PASSWORD :'product_db_password';
CREATE ROLE order_svc   LOGIN PASSWORD :'order_db_password';
CREATE ROLE payment_svc LOGIN PASSWORD :'payment_db_password';

CREATE DATABASE user_db    OWNER user_svc;
CREATE DATABASE product_db OWNER product_svc;
CREATE DATABASE order_db   OWNER order_svc;
CREATE DATABASE payment_db OWNER payment_svc;

REVOKE CONNECT ON DATABASE user_db    FROM PUBLIC;
REVOKE CONNECT ON DATABASE product_db FROM PUBLIC;
REVOKE CONNECT ON DATABASE order_db   FROM PUBLIC;
REVOKE CONNECT ON DATABASE payment_db FROM PUBLIC;

-- Extensions need a superuser to create, so they are created here rather than
-- by the service. Only Product uses vectors and trigram search.
\connect product_db
CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS pg_trgm;

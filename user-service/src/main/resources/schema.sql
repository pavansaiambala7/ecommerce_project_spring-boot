-- User's database: accounts, refresh tokens and the address book.
--
-- Same tables and constraints as the monolith's (see monolith schema.sql, which
-- was derived from the applied Flyway migrations). Idempotent: runs on every
-- start, before Hibernate validates the entities against it.

CREATE TABLE IF NOT EXISTS customer (
    id       serial PRIMARY KEY,
    address  varchar(255),
    email    varchar(255),
    password varchar(255) NOT NULL,
    role     varchar(255) NOT NULL,
    username varchar(255) NOT NULL CONSTRAINT customer_username_key UNIQUE
);
CREATE INDEX IF NOT EXISTS idx_customer_username_lower ON customer (lower(username));

CREATE TABLE IF NOT EXISTS refresh_tokens (
    id         serial PRIMARY KEY,
    token_hash varchar(64) NOT NULL CONSTRAINT refresh_tokens_token_hash_key UNIQUE,
    user_id    integer NOT NULL REFERENCES customer (id) ON DELETE CASCADE,
    expires_at timestamptz NOT NULL,
    revoked    boolean NOT NULL DEFAULT false,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_refresh_token_user ON refresh_tokens (user_id);
CREATE INDEX IF NOT EXISTS idx_refresh_token_expiry ON refresh_tokens (expires_at);

CREATE TABLE IF NOT EXISTS address (
    address_id  serial PRIMARY KEY,
    customer_id integer NOT NULL REFERENCES customer (id) ON DELETE CASCADE,
    full_name   varchar(100) NOT NULL,
    phone       varchar(15) NOT NULL,
    line1       varchar(200) NOT NULL,
    line2       varchar(200),
    landmark    varchar(120),
    city        varchar(100) NOT NULL,
    state       varchar(100) NOT NULL,
    pincode     varchar(6) NOT NULL,
    latitude    numeric(9, 6),
    longitude   numeric(9, 6),
    is_default  boolean NOT NULL DEFAULT false,
    created_at  timestamp NOT NULL DEFAULT now(),
    CONSTRAINT chk_address_phone CHECK (phone ~ '^[6-9][0-9]{9}$'),
    CONSTRAINT chk_address_pincode CHECK (pincode ~ '^[1-9][0-9]{5}$')
);
CREATE INDEX IF NOT EXISTS idx_address_customer ON address (customer_id);
CREATE UNIQUE INDEX IF NOT EXISTS uq_address_one_default_per_customer ON address (customer_id) WHERE is_default;

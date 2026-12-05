-- Order's database: carts, orders, order lines and replay records for retried
-- requests. (The outbox table comes from common's outbox-schema.sql, listed
-- after this file in spring.sql.init.schema-locations.)
--
-- The same tables as the monolith's, whose schema was derived from the applied
-- Flyway migrations. customer_id and product_id are plain ids naming rows in
-- User's and Product's databases: no foreign keys cross a service. Bringing an
-- old monolith database to this shape is scripts/migrate/legacy-upgrade.sql's
-- job, run by scripts/migrate-data.sh; this file only describes order_db.
--
-- Idempotent: runs on every start, before Hibernate validates the entities.
-- Constraints are declared inline because PostgreSQL has no
-- ADD CONSTRAINT IF NOT EXISTS; inside CREATE TABLE IF NOT EXISTS they are
-- skipped together with the table on every run after the first.

CREATE TABLE IF NOT EXISTS cart (
    id          serial PRIMARY KEY,
    customer_id integer NOT NULL CONSTRAINT uq_cart_customer UNIQUE
);

CREATE TABLE IF NOT EXISTS cart_product (
    cart_id    integer NOT NULL REFERENCES cart (id),
    product_id integer NOT NULL,
    quantity   integer NOT NULL DEFAULT 1,
    PRIMARY KEY (cart_id, product_id),
    CONSTRAINT chk_cart_product_quantity_positive CHECK (quantity > 0)
);
CREATE INDEX IF NOT EXISTS idx_cart_product_product ON cart_product (product_id);

CREATE TABLE IF NOT EXISTS orders (
    id            serial PRIMARY KEY,
    customer_id   integer NOT NULL,
    total_amount  numeric(12, 2) NOT NULL DEFAULT 0,
    status        varchar(20) NOT NULL DEFAULT 'CREATED',
    cod_confirmed boolean NOT NULL DEFAULT false,
    created_at    timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at    timestamp DEFAULT CURRENT_TIMESTAMP,
    ship_name     varchar(100),
    ship_phone    varchar(15),
    ship_line1    varchar(200),
    ship_line2    varchar(200),
    ship_landmark varchar(120),
    ship_city     varchar(100),
    ship_state    varchar(100),
    ship_pincode  varchar(6),
    CONSTRAINT chk_order_total_non_negative CHECK (total_amount >= 0)
);
CREATE INDEX IF NOT EXISTS idx_order_created ON orders (created_at DESC);
CREATE INDEX IF NOT EXISTS idx_order_customer ON orders (customer_id);
CREATE INDEX IF NOT EXISTS idx_order_customer_status ON orders (customer_id, status);
CREATE INDEX IF NOT EXISTS idx_order_status ON orders (status);

CREATE TABLE IF NOT EXISTS order_items (
    id         serial PRIMARY KEY,
    order_id   integer NOT NULL REFERENCES orders (id) ON DELETE CASCADE,
    product_id integer NOT NULL,
    product_name varchar(255),
    image_url  varchar(255),
    quantity   integer NOT NULL,
    price      numeric(12, 2) NOT NULL,
    CONSTRAINT chk_order_item_price_non_negative CHECK (price >= 0),
    CONSTRAINT chk_order_item_quantity_positive CHECK (quantity > 0)
);
CREATE INDEX IF NOT EXISTS idx_order_items_order ON order_items (order_id);
CREATE INDEX IF NOT EXISTS idx_order_items_product ON order_items (product_id);

CREATE TABLE IF NOT EXISTS idempotent_request (
    idempotency_key varchar(120) NOT NULL,
    customer_id     integer NOT NULL,
    endpoint        varchar(160) NOT NULL,
    request_hash    varchar(64) NOT NULL,
    status_code     integer,
    response_body   text,
    created_at      timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    completed_at    timestamp,
    PRIMARY KEY (customer_id, idempotency_key)
);
CREATE INDEX IF NOT EXISTS idx_idempotent_created ON idempotent_request (created_at);

-- Changes to live tables, written by hand because there are no versioned
-- migrations (README, "Schema management"). Each is a no-op once applied.
-- Bug 5: cash on delivery confirmed, so the order may ship unpaid.
ALTER TABLE orders ADD COLUMN IF NOT EXISTS cod_confirmed boolean NOT NULL DEFAULT false;

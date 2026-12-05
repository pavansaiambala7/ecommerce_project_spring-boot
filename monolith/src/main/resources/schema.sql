-- Final schema of the monolith's single database, as left by migrations V1-V16.
--
-- Derived by applying those sixteen migrations to an empty database and dumping
-- the result, not by reading them, so renames, rewritten constraints and
-- dropped tables are already folded in. It replaces Flyway: there is no
-- schema history, every statement is idempotent, and the whole file runs on
-- every start before Hibernate validates the entities against it.
--
-- Constraints are declared inline because PostgreSQL has no
-- ADD CONSTRAINT IF NOT EXISTS; inside CREATE TABLE IF NOT EXISTS they are
-- skipped together with the table on every run after the first.

-- customer, refresh_tokens and address moved to User's database (user_db).
-- They are not created here any more, and not dropped either: an existing
-- database keeps them until scripts/migrate-data.sh has copied them across.

-- category, product, search_term and stock_reservation moved to Product's
-- database (product_db) in phase 3, likewise kept but no longer created here.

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

CREATE TABLE IF NOT EXISTS payments (
    id                  serial PRIMARY KEY,
    order_id            integer NOT NULL CONSTRAINT payments_order_id_key UNIQUE,
    customer_id         integer NOT NULL,
    amount              numeric(12, 2) NOT NULL,
    method              varchar(20) NOT NULL,
    status              varchar(20) NOT NULL DEFAULT 'PENDING',
    transaction_id      varchar(255) CONSTRAINT payments_transaction_id_key UNIQUE,
    created_at          timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    razorpay_order_id   varchar(64),
    razorpay_payment_id varchar(64),
    razorpay_signature  varchar(255),
    failure_reason      varchar(255),
    CONSTRAINT chk_payment_amount_non_negative CHECK (amount >= 0)
);
CREATE INDEX IF NOT EXISTS idx_payment_order ON payments (order_id);
CREATE UNIQUE INDEX IF NOT EXISTS idx_payments_razorpay_order ON payments (razorpay_order_id)
    WHERE razorpay_order_id IS NOT NULL;
CREATE UNIQUE INDEX IF NOT EXISTS idx_payments_razorpay_payment ON payments (razorpay_payment_id)
    WHERE razorpay_payment_id IS NOT NULL;

CREATE TABLE IF NOT EXISTS razorpay_webhook_event (
    event_id     varchar(80) PRIMARY KEY,
    event_type   varchar(80) NOT NULL,
    payload      text NOT NULL,
    received_at  timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    processed_at timestamp,
    error        text
);
CREATE INDEX IF NOT EXISTS idx_webhook_received ON razorpay_webhook_event (received_at);

-- ---------------------------------------------------------------------------
-- Upgrades to a database created before the service boundaries were drawn.
--
-- Everything above describes the final shape for an empty database. These
-- bring an existing one to the same shape, and like everything else here they
-- are idempotent: on a database that is already current each one does nothing.
-- This is the hand-written step that replaces a versioned migration.
-- ---------------------------------------------------------------------------

-- Foreign keys that crossed a service boundary. The columns stay as plain ids.
ALTER TABLE cart DROP CONSTRAINT IF EXISTS cart_customer_id_fkey;
ALTER TABLE cart_product DROP CONSTRAINT IF EXISTS cart_product_product_id_fkey;
ALTER TABLE idempotent_request DROP CONSTRAINT IF EXISTS idempotent_request_customer_id_fkey;
ALTER TABLE order_items DROP CONSTRAINT IF EXISTS order_items_product_id_fkey;
ALTER TABLE orders DROP CONSTRAINT IF EXISTS orders_customer_id_fkey;
ALTER TABLE payments DROP CONSTRAINT IF EXISTS payments_order_id_fkey;

-- Order lines keep the product's name and photo from the time of ordering.
-- Backfilling existing lines reads product rows, so scripts/migrate-data.sh does
-- it (scripts/migrate/legacy-upgrade.sql) before Product's data leaves.
ALTER TABLE order_items ADD COLUMN IF NOT EXISTS product_name varchar(255);
ALTER TABLE order_items ADD COLUMN IF NOT EXISTS image_url varchar(255);

-- Payments carry their order's owner, so checking who may see one needs no call
-- to Order. Backfilled from the order, then made mandatory like a new column.
ALTER TABLE payments ADD COLUMN IF NOT EXISTS customer_id integer;
UPDATE payments pay SET customer_id = o.customer_id
  FROM orders o
 WHERE pay.order_id = o.id AND pay.customer_id IS NULL;
ALTER TABLE payments ALTER COLUMN customer_id SET NOT NULL;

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

CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS pg_trgm;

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

CREATE TABLE IF NOT EXISTS category (
    category_id serial PRIMARY KEY,
    name        varchar(255),
    parent_id   integer REFERENCES category (category_id),
    sort_order  integer NOT NULL DEFAULT 1000,
    featured    boolean NOT NULL DEFAULT false
);
CREATE INDEX IF NOT EXISTS idx_category_parent ON category (parent_id);

CREATE TABLE IF NOT EXISTS product (
    product_id   serial PRIMARY KEY,
    description  text,
    image        varchar(255),
    name         varchar(255),
    price        numeric(12, 2) NOT NULL DEFAULT 0,
    quantity     integer,
    weight       integer,
    category_id  integer REFERENCES category (category_id),
    customer_id  integer,
    embedding    vector(768),
    brand        varchar(120),
    rating       numeric(2, 1),
    rating_count integer DEFAULT 0,
    external_id  varchar(64),
    search_vector tsvector GENERATED ALWAYS AS (
        setweight(to_tsvector('english', coalesce(name, '')), 'A')
        || setweight(to_tsvector('english', coalesce(brand, '')), 'B')
        || setweight(to_tsvector('english', coalesce(description, '')), 'C')) STORED,
    mrp          numeric(12, 2),
    discount_percent smallint GENERATED ALWAYS AS (
        CASE WHEN mrp IS NOT NULL AND mrp > 0 AND mrp > price
             THEN round((mrp - price) * 100 / mrp)::smallint
             ELSE 0::smallint END) STORED,
    CONSTRAINT chk_product_mrp_not_below_price CHECK (mrp IS NULL OR mrp >= price),
    CONSTRAINT chk_product_price_non_negative CHECK (price >= 0),
    CONSTRAINT chk_product_quantity_non_negative CHECK (quantity IS NULL OR quantity >= 0),
    CONSTRAINT chk_product_rating_count_non_negative CHECK (rating_count IS NULL OR rating_count >= 0),
    CONSTRAINT chk_product_rating_range CHECK (rating IS NULL OR (rating >= 0 AND rating <= 5))
);
CREATE INDEX IF NOT EXISTS idx_product_category ON product (category_id);
CREATE INDEX IF NOT EXISTS idx_product_category_discount ON product (category_id, discount_percent DESC);
CREATE INDEX IF NOT EXISTS idx_product_category_price ON product (category_id, price);
CREATE INDEX IF NOT EXISTS idx_product_customer ON product (customer_id);
CREATE INDEX IF NOT EXISTS idx_product_embedding_hnsw ON product USING hnsw (embedding vector_cosine_ops)
    WITH (m = 16, ef_construction = 128);
CREATE UNIQUE INDEX IF NOT EXISTS idx_product_external_id ON product (external_id);
CREATE INDEX IF NOT EXISTS idx_product_name_trgm ON product USING gin (name gin_trgm_ops);
CREATE INDEX IF NOT EXISTS idx_product_price ON product (price);
CREATE INDEX IF NOT EXISTS idx_product_search_vector ON product USING gin (search_vector);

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

-- Bucket4j's PostgreSQL backend. Goes away when rate limiting moves to the gateway.
CREATE TABLE IF NOT EXISTS rate_limit_bucket (
    id         bigint PRIMARY KEY,
    state      bytea,
    updated_at timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_rate_limit_updated ON rate_limit_bucket (updated_at);

-- Search-box suggestions. Created WITH DATA, not WITH NO DATA as the migrations
-- left it: SuggestionService refreshes it CONCURRENTLY, which fails on a view
-- that has never been populated, and its first scheduled run is fifteen minutes
-- after start. A migration used to do that first refresh; data.sql does it now.
CREATE MATERIALIZED VIEW IF NOT EXISTS search_term AS
 WITH source AS (
         SELECT p.product_id,
            TRIM(BOTH FROM split_part(regexp_replace((p.name)::text, ' by [^(]+'::text, ' '::text), '('::text, 1)) AS title
           FROM public.product p
        ), words AS (
         SELECT w.w AS term,
            'word'::text AS kind,
            0 AS category_id,
            (count(DISTINCT s.product_id))::integer AS hits
           FROM source s,
            LATERAL regexp_split_to_table(lower(s.title), '[^[:alnum:]]+'::text) w(w)
          WHERE ((length(w.w) >= 3) AND (w.w !~ '^[0-9]'::text) AND (w.w <> ALL (ARRAY['and'::text, 'for'::text, 'the'::text, 'with'::text, 'set'::text, 'pack'::text, 'pcs'::text, 'from'::text, 'new'::text])))
          GROUP BY w.w
        ), phrases AS (
         SELECT v.phrase AS term,
            'phrase'::text AS kind,
            0 AS category_id,
            (count(DISTINCT s.product_id))::integer AS hits
           FROM ((source s
             CROSS JOIN LATERAL ( SELECT regexp_split_to_array(lower(s.title), '\s+'::text) AS parts) t)
             CROSS JOIN LATERAL ( VALUES (array_to_string(t.parts[1:2], ' '::text)), (array_to_string(t.parts[1:3], ' '::text))) v(phrase))
          WHERE ((array_length(t.parts, 1) >= 2) AND (v.phrase !~ '\m(black|white|blue|grey|gray|red|green|pink|beige|navy|tan|olive|silver|gold|maroon|charcoal|peach|lavender|teal|brown|yellow|orange|coral|nude|berry|natural|sunburst|wenge|terracotta|assorted|steel|multicolour|midnight|starlight|platinum)\M'::text))
          GROUP BY v.phrase
        ), brands AS (
         SELECT lower((product.brand)::text) AS term,
            'brand'::text AS kind,
            0 AS category_id,
            (count(*))::integer AS hits
           FROM public.product
          WHERE ((product.brand IS NOT NULL) AND ((product.brand)::text <> ''::text))
          GROUP BY (lower((product.brand)::text))
        ), departments AS (
         SELECT lower((c.name)::text) AS term,
            'category'::text AS kind,
            min(c.category_id) AS category_id,
            (max(( SELECT count(*) AS count
                   FROM public.product p
                  WHERE ((p.category_id = c.category_id) OR (p.category_id IN ( SELECT ch.category_id
                           FROM public.category ch
                          WHERE (ch.parent_id = c.category_id)))))))::integer AS hits
           FROM public.category c
          GROUP BY (lower((c.name)::text))
        )
 SELECT words.term,
    words.kind,
    words.category_id,
    words.hits
   FROM words
UNION ALL
 SELECT phrases.term,
    phrases.kind,
    phrases.category_id,
    phrases.hits
   FROM phrases
UNION ALL
 SELECT brands.term,
    brands.kind,
    brands.category_id,
    brands.hits
   FROM brands
UNION ALL
 SELECT departments.term,
    departments.kind,
    departments.category_id,
    departments.hits
   FROM departments
  WITH DATA;
CREATE UNIQUE INDEX IF NOT EXISTS uq_search_term ON search_term (term, kind, category_id);
CREATE INDEX IF NOT EXISTS idx_search_term_prefix ON search_term (term text_pattern_ops);
CREATE INDEX IF NOT EXISTS idx_search_term_trgm ON search_term USING gin (term gin_trgm_ops);

-- Stock taken for an order, by Product on Order's behalf. The reservation id is
-- the order id. items records exactly what was taken - product, quantity, and the
-- price, name and photo at that moment - so a release returns precisely that,
-- and a retried reservation can be answered with the first result.
CREATE TABLE IF NOT EXISTS stock_reservation (
    reservation_id integer PRIMARY KEY,
    status         varchar(16) NOT NULL,
    items          jsonb NOT NULL,
    created_at     timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    released_at    timestamp,
    CONSTRAINT chk_reservation_status CHECK (status IN ('RESERVED', 'RELEASED'))
);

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
ALTER TABLE product DROP CONSTRAINT IF EXISTS product_customer_id_fkey;

-- Order lines keep the product's name and photo from the time of ordering.
-- Existing lines take today's, the closest record there is.
ALTER TABLE order_items ADD COLUMN IF NOT EXISTS product_name varchar(255);
ALTER TABLE order_items ADD COLUMN IF NOT EXISTS image_url varchar(255);
UPDATE order_items oi SET product_name = p.name, image_url = p.image
  FROM product p
 WHERE oi.product_id = p.product_id AND oi.product_name IS NULL;

-- Payments carry their order's owner, so checking who may see one needs no call
-- to Order. Backfilled from the order, then made mandatory like a new column.
ALTER TABLE payments ADD COLUMN IF NOT EXISTS customer_id integer;
UPDATE payments pay SET customer_id = o.customer_id
  FROM orders o
 WHERE pay.order_id = o.id AND pay.customer_id IS NULL;
ALTER TABLE payments ALTER COLUMN customer_id SET NOT NULL;

-- Orders placed before reservations existed still hold their stock, and
-- releasing it now goes through their reservation. Without one, cancelling such
-- an order would silently keep the units. Each order still holding stock gets
-- the reservation it would have had; ON CONFLICT leaves every later one alone.
INSERT INTO stock_reservation (reservation_id, status, items)
SELECT o.id, 'RESERVED',
       jsonb_agg(jsonb_build_object('productId', oi.product_id, 'quantity', oi.quantity,
                                    'unitPrice', oi.price, 'name', oi.product_name,
                                    'imageUrl', oi.image_url) ORDER BY oi.id)
  FROM orders o
  JOIN order_items oi ON oi.order_id = o.id
 WHERE o.status IN ('CREATED', 'PAID', 'SHIPPED', 'DELIVERED')
 GROUP BY o.id
ON CONFLICT (reservation_id) DO NOTHING;

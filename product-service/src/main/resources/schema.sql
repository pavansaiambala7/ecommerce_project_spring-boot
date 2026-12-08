-- Product's database: departments, products, search suggestions and stock
-- reservations.
--
-- Idempotent: runs on every start, before Hibernate validates the entities.

CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS pg_trgm;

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
    -- Width of the search model's vectors (bge-small-en-v1.5: 384). An existing
    -- database created at another width is resized at startup by EmbeddingColumn.
    embedding    vector(384),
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
CREATE INDEX IF NOT EXISTS idx_product_embedding_hnsw ON product USING hnsw (embedding vector_cosine_ops)
    WITH (m = 16, ef_construction = 128);
CREATE UNIQUE INDEX IF NOT EXISTS idx_product_external_id ON product (external_id);
CREATE INDEX IF NOT EXISTS idx_product_name_trgm ON product USING gin (name gin_trgm_ops);
CREATE INDEX IF NOT EXISTS idx_product_price ON product (price);
CREATE INDEX IF NOT EXISTS idx_product_search_vector ON product USING gin (search_vector);

-- Words shoppers use that product text does not: "chappal" for sandals,
-- "mobile" for phone. One-way rows expand only the term; two-way rows expand
-- both ways. Edited through /api/admin/search/synonyms; QueryUnderstanding
-- reloads them at once.
CREATE TABLE IF NOT EXISTS search_synonym (
    term     varchar(80)  NOT NULL,
    synonym  varchar(80)  NOT NULL,
    two_way  boolean      NOT NULL DEFAULT false,
    PRIMARY KEY (term, synonym),
    CONSTRAINT chk_search_synonym_lower CHECK (term = lower(term) AND synonym = lower(synonym)),
    CONSTRAINT chk_search_synonym_distinct CHECK (term <> synonym)
);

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

-- Units sold per product per day, for search ranking. Rebuilt for the last 90
-- days by ProductSignalService from stock_reservation: Order reserves stock
-- here for every order and releases it (through its outbox) when the order is
-- cancelled, fails, is refunded or stays unpaid past its expiry, so a
-- reservation still RESERVED is an order that holds its units. Counted only
-- once it is older than the unpaid-order expiry, so an abandoned cart never
-- counts as a sale.
CREATE TABLE IF NOT EXISTS product_sales (
    product_id integer NOT NULL,
    day        date    NOT NULL,
    units      integer NOT NULL,
    PRIMARY KEY (product_id, day)
);

-- Per-product ranking features, each scaled to 0..1, refreshed every fifteen
-- minutes and after an import. A product with no row ranks as if every
-- feature were 0.
CREATE TABLE IF NOT EXISTS product_signal (
    product_id   integer PRIMARY KEY REFERENCES product (product_id) ON DELETE CASCADE,
    sales_score  real NOT NULL DEFAULT 0,
    rating_score real NOT NULL DEFAULT 0,
    in_stock     real NOT NULL DEFAULT 0,
    refreshed_at timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- What shoppers search for, for "popular searches" in the search box. One row
-- per normalised query; counts are batched in memory and written every few
-- seconds (SearchQueryLog), so a search never waits on this table. Only
-- queries that found something are offered back, and only once enough
-- searches stand behind them that no single person's query is shown to others.
CREATE TABLE IF NOT EXISTS search_query_stat (
    query        varchar(60) PRIMARY KEY,
    searches     bigint    NOT NULL DEFAULT 0,
    last_results bigint    NOT NULL DEFAULT 0,
    last_seen    timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_search_query_stat_prefix ON search_query_stat (query text_pattern_ops);

-- How many products in each department use a word in their name, so
-- suggestions typed while browsing a department can favour its own words.
-- Rebuilt with the suggestions.
CREATE TABLE IF NOT EXISTS search_term_category (
    term        varchar(80) NOT NULL,
    category_id integer     NOT NULL,
    hits        integer     NOT NULL,
    PRIMARY KEY (term, category_id)
);

-- What happened after a search, for measuring search online: the search
-- itself (written by the server) and what the shopper did with its results -
-- a click, an add to cart, a checkout - sent by the storefront with the
-- search's id. Deleted after 180 days (SearchEventService). user_id is set
-- only for a signed-in shopper; session_id is a random id the browser makes
-- up, not a login. variant is the A/B arm the search ran in.
CREATE TABLE IF NOT EXISTS search_event (
    event_id     bigserial PRIMARY KEY,
    search_id    uuid        NOT NULL,
    type         varchar(16) NOT NULL,
    user_id      integer,
    session_id   varchar(64),
    variant      varchar(32),
    query        varchar(200),
    results      bigint,
    latency_ms   integer,
    product_id   integer,
    position     integer,
    corrected    boolean,
    created_at   timestamp   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_search_event_type CHECK (type IN ('search', 'click', 'add_to_cart', 'checkout'))
);
CREATE INDEX IF NOT EXISTS idx_search_event_created ON search_event (created_at);
CREATE INDEX IF NOT EXISTS idx_search_event_search ON search_event (search_id);
CREATE INDEX IF NOT EXISTS idx_search_event_user ON search_event (user_id, created_at) WHERE user_id IS NOT NULL;

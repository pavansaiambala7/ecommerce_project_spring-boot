-- Brings a database created by the monolith (Flyway V1-V16, commit fd89ed4) to
-- the shape the services' data is copied from. Run by scripts/migrate-data.sh
-- against the monolith's database before copying; never by a service.
--
-- This is the upgrade section the monolith's schema.sql carried while the
-- boundaries were drawn inside it (phase 1). It moved here when Product left the
-- monolith's database, because it reads product rows to backfill order lines and
-- writes the stock reservations Product now owns. Idempotent: on a database that
-- is already current every statement does nothing.

SET client_min_messages = warning;

-- Stock taken for an order, recorded per order so it can be given back exactly.
CREATE TABLE IF NOT EXISTS stock_reservation (
    reservation_id integer PRIMARY KEY,
    status         varchar(16) NOT NULL,
    items          jsonb NOT NULL,
    created_at     timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    released_at    timestamp,
    CONSTRAINT chk_reservation_status CHECK (status IN ('RESERVED', 'RELEASED'))
);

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

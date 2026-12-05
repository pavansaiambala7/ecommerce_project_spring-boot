-- Payment's database: payments, Razorpay webhook events, and the replay records
-- for retried requests. (The outbox table comes from common's outbox-schema.sql,
-- listed after this file in spring.sql.init.schema-locations.)
--
-- The same tables as the monolith's. payments.order_id names an order in
-- Order's database: a plain id, no foreign key. Idempotent: runs on every start.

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

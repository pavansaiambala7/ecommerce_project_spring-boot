-- The transactional outbox, for every service that tells another what happened.
-- Listed after the service's own schema.sql in spring.sql.init.schema-locations.
--
-- A row is written in the same transaction as the change it announces, so the
-- message exists exactly when the change does; the relay delivers it afterwards
-- over HTTP and retries until the receiver answers. Receivers are idempotent,
-- because a message whose answer was lost is sent again.
CREATE TABLE IF NOT EXISTS outbox (
    id              bigserial PRIMARY KEY,
    destination     varchar(40)  NOT NULL,
    path            varchar(255) NOT NULL,
    body            text         NOT NULL,
    created_at      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    attempts        integer      NOT NULL DEFAULT 0,
    next_attempt_at timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    status          varchar(16)  NOT NULL DEFAULT 'PENDING',
    last_error      varchar(500),
    finished_at     timestamp,
    CONSTRAINT chk_outbox_status CHECK (status IN ('PENDING', 'DELIVERED', 'REFUSED', 'DEAD'))
);
CREATE INDEX IF NOT EXISTS idx_outbox_due ON outbox (next_attempt_at) WHERE status = 'PENDING';

CREATE TABLE gateway_payments (
    transaction_reference VARCHAR(80) PRIMARY KEY,
    instruction_reference VARCHAR(50) NOT NULL,
    merchant_account VARCHAR(100) NOT NULL,
    idempotency_key VARCHAR(100) NOT NULL,
    amount BIGINT NOT NULL CHECK (amount > 0),
    currency VARCHAR(3) NOT NULL CHECK (currency = 'MYR'),
    direction VARCHAR(12) NOT NULL CHECK (direction IN ('DEPOSIT', 'WITHDRAWAL')),
    accepted_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (merchant_account, idempotency_key),
    UNIQUE (merchant_account, instruction_reference)
);

CREATE TABLE gateway_webhook_outbox (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    transaction_reference VARCHAR(80) NOT NULL REFERENCES gateway_payments(transaction_reference),
    event_id UUID NOT NULL,
    payload BYTEA NOT NULL,
    canonical BOOLEAN NOT NULL,
    available_at TIMESTAMPTZ NOT NULL,
    next_attempt_at TIMESTAMPTZ NOT NULL,
    attempts INT NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    delivered_at TIMESTAMPTZ,
    dead_at TIMESTAMPTZ,
    CHECK (delivered_at IS NULL OR dead_at IS NULL)
);

CREATE UNIQUE INDEX uq_gateway_canonical ON gateway_webhook_outbox (transaction_reference) WHERE canonical;
CREATE INDEX idx_gateway_due ON gateway_webhook_outbox (next_attempt_at, id)
    WHERE delivered_at IS NULL AND dead_at IS NULL;

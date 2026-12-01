ALTER TABLE funding_operations
    ADD COLUMN provider_id VARCHAR(40) NOT NULL DEFAULT 'SIMULATOR' CHECK (btrim(provider_id) <> ''),
    ADD COLUMN merchant_account VARCHAR(100) NOT NULL DEFAULT 'FINWALLET_SIM' CHECK (btrim(merchant_account) <> '');

ALTER TABLE funding_operations
    DROP CONSTRAINT funding_operations_provider_event_reference_key,
    ADD CONSTRAINT uq_funding_terminal_provider_event UNIQUE (provider_id, provider_event_reference);

-- Keep receipt identities even if an operator later archives the original operation.
CREATE TABLE funding_provider_events (
    provider_id VARCHAR(40) NOT NULL CHECK (btrim(provider_id) <> ''),
    event_id VARCHAR(100) NOT NULL CHECK (btrim(event_id) <> ''),
    operation_reference VARCHAR(50) NOT NULL,
    transaction_reference VARCHAR(80) NOT NULL,
    merchant_account VARCHAR(100) NOT NULL,
    amount BIGINT NOT NULL CHECK (amount > 0),
    currency VARCHAR(3) NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    direction VARCHAR(12) NOT NULL CHECK (direction IN ('DEPOSIT', 'WITHDRAWAL')),
    outcome VARCHAR(20) NOT NULL CHECK (outcome IN ('SUCCESS', 'DEFINITIVE_FAILURE', 'PROCESSING')),
    occurred_at TIMESTAMPTZ NOT NULL,
    received_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    disposition VARCHAR(20) NOT NULL CHECK (disposition IN ('APPLIED', 'ACKNOWLEDGED', 'CONFLICT')),
    PRIMARY KEY (provider_id, event_id)
);

CREATE INDEX idx_funding_provider_events_operation ON funding_provider_events (operation_reference, received_at);

-- Earlier terminal postings came only from the simulator. Its event clock for replay is the instruction time.
INSERT INTO funding_provider_events
    (provider_id, event_id, operation_reference, transaction_reference, merchant_account,
     amount, currency, direction, outcome, occurred_at, received_at, disposition)
SELECT provider_id, provider_event_reference, reference, provider_reference, merchant_account,
       amount, currency, operation_type, CASE status WHEN 'COMPLETED' THEN 'SUCCESS' ELSE 'DEFINITIVE_FAILURE' END,
       created_at, resolved_at, 'APPLIED'
FROM funding_operations
WHERE provider_event_reference IS NOT NULL;

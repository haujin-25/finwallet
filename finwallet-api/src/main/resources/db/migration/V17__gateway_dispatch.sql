ALTER TABLE funding_operations
    ADD COLUMN gateway_attempts INT NOT NULL DEFAULT 0 CHECK (gateway_attempts >= 0),
    ADD COLUMN gateway_next_attempt_at TIMESTAMPTZ,
    ADD COLUMN gateway_acknowledged_at TIMESTAMPTZ;

CREATE INDEX idx_gateway_dispatch_pending ON funding_operations (gateway_next_attempt_at, id)
    WHERE provider_id = 'HTTP_SIMULATOR' AND status = 'PENDING' AND gateway_acknowledged_at IS NULL;

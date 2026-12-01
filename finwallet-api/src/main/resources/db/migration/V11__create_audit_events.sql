CREATE TABLE audit_events (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_type VARCHAR(30) NOT NULL,
    actor_user_id BIGINT CHECK (actor_user_id > 0),
    resource_type VARCHAR(20) NOT NULL,
    resource_id VARCHAR(64) CHECK (btrim(resource_id) <> ''),
    outcome VARCHAR(10) NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    correlation_id UUID NOT NULL,
    metadata JSONB NOT NULL DEFAULT '{}' CHECK (jsonb_typeof(metadata) = 'object'),
    CONSTRAINT chk_audit_event_shape CHECK (
        (event_type = 'LOGIN' AND resource_type = 'ACCOUNT' AND (
            (outcome = 'SUCCESS' AND actor_user_id IS NOT NULL AND resource_id IS NOT NULL)
            OR (outcome = 'FAILURE' AND actor_user_id IS NULL AND resource_id IS NULL)
        ))
        OR (event_type = 'TRANSFER' AND resource_type = 'TRANSFER' AND actor_user_id IS NOT NULL AND (
            (outcome = 'SUCCESS' AND resource_id IS NOT NULL)
            OR (outcome = 'DENIED' AND resource_id IS NULL)
        ))
        OR (event_type IN ('WALLET_FREEZE', 'WALLET_UNFREEZE') AND resource_type = 'WALLET'
            AND outcome = 'SUCCESS' AND actor_user_id IS NOT NULL AND resource_id IS NOT NULL)
        OR (event_type = 'ACCESS_DENIED' AND resource_type = 'API'
            AND outcome = 'DENIED' AND resource_id IS NOT NULL)
    )
);

CREATE INDEX idx_audit_events_order ON audit_events (occurred_at DESC, id DESC);
CREATE INDEX idx_audit_events_type ON audit_events (event_type, occurred_at DESC, id DESC);
CREATE INDEX idx_audit_events_resource ON audit_events (resource_type, resource_id, occurred_at DESC, id DESC);
CREATE INDEX idx_audit_events_correlation ON audit_events (correlation_id);
CREATE UNIQUE INDEX uq_audit_transfer_success ON audit_events (resource_id)
    WHERE event_type = 'TRANSFER' AND outcome = 'SUCCESS';

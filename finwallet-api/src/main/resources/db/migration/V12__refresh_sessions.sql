CREATE TABLE refresh_sessions (
    id UUID PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    issued_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL CHECK (expires_at > issued_at),
    revoked_at TIMESTAMPTZ CHECK (revoked_at >= issued_at),
    last_rotated_at TIMESTAMPTZ CHECK (last_rotated_at >= issued_at AND last_rotated_at < expires_at)
);

CREATE INDEX idx_refresh_sessions_user ON refresh_sessions (user_id);
CREATE INDEX idx_refresh_sessions_expiry ON refresh_sessions (expires_at, id);

-- Tokens inherit their family's expiry and revocation state.
CREATE TABLE refresh_tokens (
    token_hash BYTEA PRIMARY KEY CHECK (octet_length(token_hash) = 32),
    session_id UUID NOT NULL REFERENCES refresh_sessions(id) ON DELETE CASCADE,
    issued_at TIMESTAMPTZ NOT NULL,
    consumed_at TIMESTAMPTZ CHECK (consumed_at >= issued_at)
);

CREATE INDEX idx_refresh_tokens_session ON refresh_tokens (session_id);
CREATE UNIQUE INDEX uq_refresh_tokens_unconsumed ON refresh_tokens (session_id) WHERE consumed_at IS NULL;


ALTER TABLE audit_events DROP CONSTRAINT chk_audit_event_shape;
ALTER TABLE audit_events ADD CONSTRAINT chk_audit_event_shape CHECK (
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
    OR (resource_type = 'SESSION' AND (
        (event_type = 'REFRESH' AND outcome = 'FAILURE' AND actor_user_id IS NULL AND resource_id IS NULL)
        OR (event_type IN ('REFRESH', 'LOGOUT') AND outcome = 'SUCCESS'
            AND actor_user_id IS NOT NULL AND resource_id IS NOT NULL)
        OR (event_type = 'REFRESH_REUSE' AND outcome = 'DENIED'
            AND actor_user_id IS NULL AND resource_id IS NOT NULL)
    ))
);

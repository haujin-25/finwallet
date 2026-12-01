CREATE TABLE password_reset_tokens (
    token_hash BYTEA PRIMARY KEY CHECK (octet_length(token_hash) = 32),
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL CHECK (expires_at > created_at),
    consumed_at TIMESTAMPTZ CHECK (consumed_at >= created_at)
);

CREATE INDEX idx_password_reset_expiry ON password_reset_tokens (expires_at, token_hash);
CREATE INDEX idx_password_reset_user ON password_reset_tokens (user_id);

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
    OR (event_type IN ('PASSWORD_RESET_REQUESTED', 'PASSWORD_RESET_REJECTED')
        AND resource_type = 'API' AND resource_id = 'AUTH_API' AND actor_user_id IS NULL
        AND ((event_type = 'PASSWORD_RESET_REQUESTED' AND outcome = 'SUCCESS')
             OR (event_type = 'PASSWORD_RESET_REJECTED' AND outcome = 'DENIED')))
    OR (event_type IN ('PASSWORD_RESET_COMPLETED', 'RESET_SESSIONS_REVOKED')
        AND resource_type = 'ACCOUNT' AND outcome = 'SUCCESS'
        AND actor_user_id IS NOT NULL AND resource_id IS NOT NULL)
);

ALTER TABLE funding_operations ADD CONSTRAINT uq_funding_id_provider_reference UNIQUE (id, provider_reference);
ALTER TABLE funding_operations
    ADD COLUMN original_funding_id BIGINT,
    ADD COLUMN original_provider_reference VARCHAR(80),
    ADD COLUMN refund_due_at TIMESTAMPTZ,
    ADD CONSTRAINT fk_funding_refund_original FOREIGN KEY (original_funding_id, original_provider_reference)
        REFERENCES funding_operations(id, provider_reference) MATCH FULL,
    ADD CONSTRAINT chk_funding_refund_shape CHECK ((
        (original_funding_id IS NULL AND original_provider_reference IS NULL AND refund_due_at IS NULL)
        OR (original_funding_id IS NOT NULL AND original_funding_id <> id AND provider_id = 'HTTP_SIMULATOR'
            AND original_provider_reference IS NOT NULL AND
            ((operation_type = 'DEPOSIT' AND refund_due_at IS NOT NULL AND refund_due_at >= created_at)
             OR (operation_type = 'WITHDRAWAL' AND refund_due_at IS NULL)))
    ) IS TRUE);

ALTER TABLE funding_operations DROP CONSTRAINT uq_funding_wallet_type_key;
CREATE UNIQUE INDEX uq_funding_wallet_type_key ON funding_operations(wallet_id, operation_type, idempotency_key)
    WHERE original_funding_id IS NULL;
CREATE UNIQUE INDEX uq_refund_original_key ON funding_operations(original_funding_id, idempotency_key)
    WHERE original_funding_id IS NOT NULL;

ALTER TABLE funding_provider_events ADD COLUMN original_provider_reference VARCHAR(80);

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
    OR (resource_type = 'FUNDING' AND resource_id IS NOT NULL AND (
        (event_type IN ('WITHDRAWAL_DISPATCHED', 'WITHDRAWAL_CANCELLED') AND outcome = 'SUCCESS')
        OR (event_type = 'WITHDRAWAL_REVIEW' AND outcome = 'FAILURE')
        OR (event_type = 'WITHDRAWAL_SETTLED' AND outcome IN ('SUCCESS', 'FAILURE'))
    ))
    OR (resource_type = 'FUNDING' AND resource_id IS NOT NULL AND (
        (event_type = 'REFUND_REQUESTED' AND outcome = 'SUCCESS' AND actor_user_id IS NOT NULL)
        OR (event_type = 'REFUND_SETTLED' AND outcome IN ('SUCCESS', 'FAILURE'))
    ))
);

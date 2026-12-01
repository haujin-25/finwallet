ALTER TABLE funding_operations
    ADD COLUMN withdrawal_state VARCHAR(20),
    ADD COLUMN next_action_at TIMESTAMPTZ,
    ADD COLUMN dispatched_at TIMESTAMPTZ,
    ADD COLUMN review_required_at TIMESTAMPTZ;

-- Earlier releases had only a simulator with no external dispatch.
UPDATE funding_operations
SET withdrawal_state = 'AWAITING_DISPATCH', next_action_at = created_at + INTERVAL '15 minutes'
WHERE operation_type = 'WITHDRAWAL' AND status = 'PENDING';

ALTER TABLE funding_operations DROP CONSTRAINT chk_funding_resolution;
ALTER TABLE funding_operations ADD CONSTRAINT chk_funding_resolution CHECK ((
    (status = 'PENDING' AND provider_event_reference IS NULL AND resolved_at IS NULL AND
        ((operation_type = 'DEPOSIT' AND withdrawal_state IS NULL AND next_action_at IS NULL
            AND dispatched_at IS NULL AND review_required_at IS NULL)
        OR (operation_type = 'WITHDRAWAL' AND (
            (withdrawal_state = 'AWAITING_DISPATCH' AND next_action_at IS NOT NULL
                AND dispatched_at IS NULL AND review_required_at IS NULL)
            OR (withdrawal_state = 'PROCESSING' AND next_action_at IS NOT NULL
                AND dispatched_at IS NOT NULL AND review_required_at IS NULL)
            OR (withdrawal_state = 'UNKNOWN' AND next_action_at IS NULL
                AND dispatched_at IS NOT NULL AND review_required_at IS NOT NULL)))))
    OR (status IN ('COMPLETED', 'FAILED') AND resolved_at IS NOT NULL AND next_action_at IS NULL AND
        ((withdrawal_state IS NULL AND provider_event_reference IS NOT NULL
            AND (operation_type = 'WITHDRAWAL' OR (dispatched_at IS NULL AND review_required_at IS NULL)))
        OR (status = 'FAILED' AND operation_type = 'WITHDRAWAL' AND withdrawal_state = 'CANCELLED'
            AND provider_event_reference IS NULL AND dispatched_at IS NULL AND review_required_at IS NULL)))
) IS TRUE);

ALTER TABLE funding_operations ADD CONSTRAINT chk_withdrawal_timestamps CHECK (
    (next_action_at IS NULL OR next_action_at >= coalesce(dispatched_at, created_at))
    AND (dispatched_at IS NULL OR dispatched_at >= created_at)
    AND (review_required_at IS NULL OR (dispatched_at IS NOT NULL AND review_required_at >= dispatched_at))
);

CREATE INDEX idx_withdrawals_due ON funding_operations (next_action_at, id)
    WHERE next_action_at IS NOT NULL;
CREATE INDEX idx_withdrawals_review ON funding_operations (review_required_at, id)
    WHERE withdrawal_state = 'UNKNOWN';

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
);

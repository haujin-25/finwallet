ALTER TABLE gateway_payments
    ADD COLUMN original_transaction_reference VARCHAR(80) REFERENCES gateway_payments(transaction_reference),
    ADD CHECK (original_transaction_reference <> transaction_reference);
CREATE INDEX idx_gateway_refunds_original ON gateway_payments(original_transaction_reference)
    WHERE original_transaction_reference IS NOT NULL;

ALTER TABLE gateway_webhook_outbox ADD COLUMN outcome VARCHAR(20);
UPDATE gateway_webhook_outbox SET outcome = convert_from(payload, 'UTF8')::jsonb ->> 'outcome';
ALTER TABLE gateway_webhook_outbox
    ALTER COLUMN outcome SET NOT NULL,
    ADD CHECK (outcome IN ('SUCCESS', 'DEFINITIVE_FAILURE', 'PROCESSING'));

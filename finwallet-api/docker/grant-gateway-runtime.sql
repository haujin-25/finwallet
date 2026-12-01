BEGIN;
GRANT CONNECT ON DATABASE :"DBNAME" TO :"runtime_role";
GRANT USAGE ON SCHEMA public TO :"runtime_role";
GRANT SELECT, INSERT ON public.gateway_payments, public.gateway_webhook_outbox TO :"runtime_role";
GRANT UPDATE (attempts, next_attempt_at, delivered_at, dead_at)
    ON public.gateway_webhook_outbox TO :"runtime_role";
GRANT USAGE ON SEQUENCE public.gateway_webhook_outbox_id_seq TO :"runtime_role";
COMMIT;

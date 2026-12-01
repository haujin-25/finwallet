-- Run explicitly after Flyway, as the migration owner in a dedicated FinWallet database.
-- psql -X -v ON_ERROR_STOP=1 -v runtime_role=finwallet_runtime -f scripts/grant-runtime-privileges.sql
\set ON_ERROR_STOP on
BEGIN;
SET LOCAL search_path = pg_catalog, public;
SELECT set_config('finwallet.runtime_role', :'runtime_role', true);

DO $$
DECLARE
    runtime pg_roles%ROWTYPE;
BEGIN
    SELECT * INTO STRICT runtime FROM pg_roles WHERE rolname = current_setting('finwallet.runtime_role');
    IF NOT runtime.rolcanlogin OR runtime.rolname = current_user OR runtime.rolsuper
       OR runtime.rolcreaterole OR runtime.rolcreatedb OR runtime.rolreplication OR runtime.rolbypassrls
       OR EXISTS (SELECT 1 FROM pg_auth_members WHERE member = runtime.oid)
       OR EXISTS (SELECT 1 FROM pg_database WHERE datname = current_database() AND datdba = runtime.oid)
       OR has_database_privilege(runtime.oid, current_database(), 'CREATE')
       OR has_schema_privilege(runtime.oid, 'public', 'CREATE')
       OR EXISTS (SELECT 1 FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                  WHERE n.nspname = 'public' AND c.relowner = runtime.oid) THEN
        RAISE EXCEPTION 'Runtime must be a separate unprivileged login without ownership or role memberships';
    END IF;
END $$;

GRANT CONNECT ON DATABASE :"DBNAME" TO :"runtime_role";
GRANT USAGE ON SCHEMA public TO :"runtime_role";
GRANT SELECT, INSERT ON
    public.wallets, public.transfers, public.ledger_entries,
    public.funding_operations, public.funding_ledger_entries, public.funding_provider_events, public.admin_audit_logs,
    public.audit_events, public.transfer_risk_alerts, public.refresh_sessions,
    public.refresh_tokens, public.password_reset_tokens TO :"runtime_role";
GRANT SELECT ON public.users TO :"runtime_role";
GRANT INSERT (email, password_hash, full_name, status, created_at, updated_at)
    ON public.users TO :"runtime_role";
GRANT SELECT ON public.funding_accounts TO :"runtime_role";
GRANT UPDATE (password_hash, credential_version, updated_at) ON public.users TO :"runtime_role";
GRANT UPDATE (user_id, currency, balance, reserved_balance, status, created_at, updated_at)
    ON public.wallets TO :"runtime_role";
GRANT UPDATE (status, provider_event_reference, resolved_at, withdrawal_state, next_action_at, dispatched_at, review_required_at,
    gateway_attempts, gateway_next_attempt_at, gateway_acknowledged_at)
    ON public.funding_operations TO :"runtime_role";
GRANT UPDATE (revoked_at, last_rotated_at) ON public.refresh_sessions TO :"runtime_role";
GRANT UPDATE (consumed_at) ON public.refresh_tokens, public.password_reset_tokens TO :"runtime_role";
GRANT DELETE ON public.refresh_sessions, public.password_reset_tokens TO :"runtime_role";
GRANT USAGE ON SEQUENCE public.users_id_seq, public.wallets_id_seq, public.transfers_id_seq,
    public.ledger_entries_id_seq, public.funding_operations_id_seq, public.funding_ledger_entries_id_seq,
    public.admin_audit_logs_id_seq, public.audit_events_id_seq, public.transfer_risk_alerts_id_seq TO :"runtime_role";

DO $$
DECLARE
    runtime name := current_setting('finwallet.runtime_role');
    relation text;
BEGIN
    FOREACH relation IN ARRAY ARRAY['transfers', 'ledger_entries', 'funding_ledger_entries',
                                    'admin_audit_logs', 'audit_events', 'transfer_risk_alerts', 'funding_provider_events'] LOOP
        IF has_any_column_privilege(runtime, 'public.' || relation, 'UPDATE')
           OR has_table_privilege(runtime, 'public.' || relation, 'DELETE,TRUNCATE,TRIGGER') THEN
            RAISE EXCEPTION 'Runtime can modify protected relation % through an existing grant', relation;
        END IF;
    END LOOP;
    IF has_column_privilege(runtime, 'public.users', 'role', 'UPDATE,INSERT')
       OR has_table_privilege(runtime, 'public.flyway_schema_history', 'INSERT,UPDATE,DELETE,TRUNCATE') THEN
        RAISE EXCEPTION 'Runtime has unsafe user role or Flyway history privileges';
    END IF;
END $$;
COMMIT;

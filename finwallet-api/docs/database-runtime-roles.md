# PostgreSQL runtime and migration roles

Use a dedicated database for FinWallet. Flyway runs as the migration owner. The application connects as a separate runtime login. The runtime role can read and append to historical journal and audit tables. It cannot update, delete, truncate, or create triggers on them. The application can still post funds, rotate sessions, update passwords, and purge expired credentials.

## Cutover for an existing database

1. Back up the database, restore it into staging, and record existing database, schema, table, sequence, and role grants. Identify the role that currently owns the FinWallet objects and Flyway history. Normally this is the current datasource login. Retain it as the migration owner and remove its credential from the application deployment after cutover. If objects have mixed owners, explicitly transfer the relevant objects to the migration owner first. Avoid a database-wide ownership reassignment in a shared database.
2. Create a **new** runtime login using a database administrator. Give it no elevated attributes or role memberships. Set its password interactively or through your secret manager. Ensure the runtime cannot create objects in the database or in `public`. If an upgraded PostgreSQL installation grants schema creation to `PUBLIC`, remove it during the reviewed production change before running the grant script.
3. Run Flyway through V18 using the migration owner. For Flyway CLI, inject `FLYWAY_URL`, `FLYWAY_USER`, and `FLYWAY_PASSWORD` into the migration job and run `flyway -locations=filesystem:src/main/resources/db/migration migrate` from the backend directory. In every later release, update the grant allowlist for new objects or changed write paths, then apply it after migrations and before starting the runtime.
4. Apply the opt-in script while connected as the migration owner. It checks the runtime role, grants access to the known objects, and aborts if existing effective grants permit rewriting protected history or setting administrative roles. The script does not revoke existing application or local database privileges.

```sql
CREATE ROLE finwallet_runtime LOGIN NOSUPERUSER NOCREATEROLE NOCREATEDB NOREPLICATION NOBYPASSRLS;
\password finwallet_runtime
```

```sh
# Set PGHOST, PGPORT, PGDATABASE and PGUSER for the reviewed migration connection.
psql -X -v ON_ERROR_STOP=1 -v runtime_role=finwallet_runtime -f scripts/grant-runtime-privileges.sql
```

5. Set `SPRING_DATASOURCE_USERNAME=finwallet_runtime`, provide its datasource password, and set `SPRING_FLYWAY_ENABLED=false` in the application deployment. Run Flyway from a separate migration job. Verify the runtime health and smoke-test registration, login, financial posting, admin operations, and session cleanup. Then rotate the migration credential and limit it to the migration job. Retain a controlled rollback path to restore the previous release without putting the owner credentials back into regular service.

A database administrator can still alter records. This policy restricts the application role. Keep privileged access separately controlled and audited.

## Regression checks

On a disposable PostgreSQL database, apply migrations and the same script, then allow the test connection role to `SET ROLE` to the test runtime login. Set `FINWALLET_TEST_RUNTIME_ROLE` to that login and run `./mvnw test`. The privilege tests verify normal registration and financial posting under the restricted role, and require PostgreSQL permission error `42501` for protected writes and DDL. Never grant test-role membership to production application logins.

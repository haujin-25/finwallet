#!/bin/sh
set -eu

# The official image executes this only while initializing a fresh data volume.
psql -X -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d postgres <<'SQL'
\getenv database APP_DATABASE
\getenv owner MIGRATION_USER
\getenv owner_password MIGRATION_PASSWORD
\getenv runtime RUNTIME_USER
\getenv runtime_password RUNTIME_PASSWORD
CREATE ROLE :"owner" LOGIN PASSWORD :'owner_password';
CREATE ROLE :"runtime" LOGIN PASSWORD :'runtime_password';
CREATE DATABASE :"database" OWNER :"owner";
REVOKE ALL ON DATABASE :"database" FROM PUBLIC;
SQL

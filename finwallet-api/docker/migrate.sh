#!/bin/sh
set -eu

case "$1" in
    backend) grants=/app/grant-runtime-privileges.sql ;;
    gateway) grants=/app/grant-gateway-runtime.sql ;;
    *) exit 2 ;;
esac

java -Dloader.main=finwallet_gateway.DatabaseMigration -cp /app/finwallet.jar \
    org.springframework.boot.loader.launch.PropertiesLauncher "$1"
PGPASSWORD="$MIGRATION_PASSWORD" psql -X -v ON_ERROR_STOP=1 \
    -h "$PGHOST" -U "$MIGRATION_USER" -d "$PGDATABASE" -v runtime_role="$RUNTIME_USER" -f "$grants"

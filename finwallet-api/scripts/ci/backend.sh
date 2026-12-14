#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."

: "${CI_DIAGNOSTICS_DIR:?Set a disposable diagnostic directory}"
umask 077
mkdir -p "$CI_DIAGNOSTICS_DIR"
summary="$CI_DIAGNOSTICS_DIR/summary.txt"
: > "$summary"
stage=configuration
record() { printf '%s\n' "$*" | tee -a "$summary"; }
trap 'result=$?; if ((result != 0)); then record "Failed stage: $stage (exit $result)"; fi' EXIT

: "${CI_POSTGRES_PASSWORD:?Set the disposable bootstrap password}"
for port in "${CI_POSTGRES_PORT:-}" "${CI_REDIS_PORT:-}"; do
    [[ "$port" =~ ^[1-9][0-9]{0,4}$ ]] && ((port <= 65535)) || {
        record "Both service ports must be valid."
        exit 1
    }
done

stage=postgres-readiness
postgres=(psql -X -h 127.0.0.1 -p "$CI_POSTGRES_PORT" -d finwallet_ci -v ON_ERROR_STOP=1)
connect_postgres() {
    local user=$1 password=$2
    shift 2
    env -i "PATH=$PATH" LC_ALL=C PGCONNECT_TIMEOUT=3 \
        PGOPTIONS='-c statement_timeout=5000 -c lock_timeout=3000' \
        "PGPASSWORD=$password" "CI_FIXTURE_PASSWORD=${CI_FIXTURE_PASSWORD:-}" \
        "${postgres[@]}" -U "$user" "$@"
}
bootstrap() { connect_postgres finwallet_ci_bootstrap "$CI_POSTGRES_PASSWORD" "$@"; }
if ! probe=$(bootstrap -Atqc 'SELECT 1' 2>&1); then
    case "$probe" in
        *"password authentication failed"*) record "PostgreSQL bootstrap authentication failed." ;;
        *) record "PostgreSQL bootstrap connection failed." ;;
    esac
    exit 1
fi
record "PostgreSQL connectivity passed."

stage=redis-readiness
if ! python3 - "$CI_REDIS_PORT" <<'PY'
import socket
import sys

try:
    with socket.create_connection(("127.0.0.1", int(sys.argv[1])), timeout=3) as connection:
        connection.sendall(b"*1\r\n$4\r\nPING\r\n")
        with connection.makefile("rb") as response:
            if response.readline(32) != b"+PONG\r\n":
                raise SystemExit(1)
except OSError:
    raise SystemExit(1) from None
PY
then
    record "Redis PING failed."
    exit 1
fi
record "Redis connectivity passed."

stage=database-bootstrap
export CI_FIXTURE_PASSWORD
CI_FIXTURE_PASSWORD=$(python3 -c 'import secrets; print(secrets.token_urlsafe(32))')
if [[ "${GITHUB_ACTIONS:-}" = true ]]; then
    printf '::add-mask::%s\n' "$CI_FIXTURE_PASSWORD"
fi
bootstrap >/dev/null 2>&1 <<'SQL'
\getenv fixture_password CI_FIXTURE_PASSWORD
BEGIN;
DO $$
BEGIN
    IF EXISTS (SELECT FROM pg_class WHERE relnamespace = 'public'::regnamespace)
       OR EXISTS (SELECT FROM pg_namespace
                  WHERE nspname NOT IN ('public', 'information_schema') AND nspname !~ '^pg_') THEN
        RAISE EXCEPTION 'CI fixture database must be empty';
    END IF;
END $$;
CREATE ROLE finwallet_ci_fixture LOGIN PASSWORD :'fixture_password' NOINHERIT;
CREATE ROLE finwallet_ci_runtime LOGIN;
GRANT finwallet_ci_runtime TO finwallet_ci_fixture;
ALTER DATABASE finwallet_ci OWNER TO finwallet_ci_fixture;
ALTER SCHEMA public OWNER TO finwallet_ci_fixture;
REVOKE ALL ON DATABASE finwallet_ci FROM PUBLIC;
COMMIT;
SQL
fixture() { connect_postgres finwallet_ci_fixture "$CI_FIXTURE_PASSWORD" "$@"; }
fixture -Atqc 'SELECT 1' >/dev/null 2>&1
record "Fixture and restricted roles created."

scratch=$(mktemp -d)
trap 'result=$?; if ((result != 0)); then record "Failed stage: $stage (exit $result)"; fi; if [[ "${CI_KEEP_LOCAL_LOGS:-}" = 1 && "${GITHUB_ACTIONS:-}" != true ]]; then printf "Private diagnostics: %s\n" "$scratch"; else rm -rf -- "$scratch"; fi' EXIT

# Use fresh Spring settings without importing the developer's shell or .env.
maven_env=(
    "PATH=$PATH" "HOME=$HOME"
    "SPRING_DATASOURCE_URL=jdbc:postgresql://127.0.0.1:$CI_POSTGRES_PORT/finwallet_ci?connectTimeout=3"
    SPRING_DATASOURCE_USERNAME=finwallet_ci_fixture "SPRING_DATASOURCE_PASSWORD=$CI_FIXTURE_PASSWORD"
    SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE=6 SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE=0
    REDIS_HOST=127.0.0.1 "REDIS_PORT=$CI_REDIS_PORT"
    "FINWALLET_TEST_REDIS_PORT=$CI_REDIS_PORT" FINWALLET_TEST_RUNTIME_ROLE=finwallet_ci_runtime
)
maven_flags=(-B -ntp)
if [[ -n "${JAVA_HOME:-}" ]]; then maven_env+=("JAVA_HOME=$JAVA_HOME"); fi
if [[ -n "${CI_MAVEN_REPOSITORY:-}" ]]; then maven_flags+=("-Dmaven.repo.local=$CI_MAVEN_REPOSITORY"); fi
run_maven() {
    env -i "${maven_env[@]}" ./mvnw "${maven_flags[@]}" "$@" >"$scratch/$stage.log" 2>&1
}
stage=flyway-bootstrap
bootstrap_xml=target/surefire-reports/TEST-finwallet_api.FinwalletApiApplicationTests.xml
rm -f -- "$bootstrap_xml"
bootstrap_status=0
run_maven -Dtest=FinwalletApiApplicationTests test || bootstrap_status=$?
if ((bootstrap_status != 0)); then
    category=$(python3 scripts/ci/failure_diagnostics.py "$scratch/$stage.log" "$bootstrap_xml") || category=unavailable
    record "Bootstrap command: Maven Spring context test; exit=$bootstrap_status; deadline=not imposed by launcher."
    record "Bootstrap classification: $category. PostgreSQL, Redis and fixture-role login passed before Maven."
    exit "$bootstrap_status"
fi
stage=runtime-grants
fixture -v runtime_role=finwallet_ci_runtime -f scripts/grant-runtime-privileges.sql >/dev/null 2>&1
record "Flyway bootstrap and restricted runtime grants passed."

stage=completed-expiry-trace
env -i "${maven_env[@]}" FINWALLET_TRACE_SAMPLE_RATE=1 FINWALLET_TRACE_EVIDENCE=true \
    ./mvnw "${maven_flags[@]}" '-Dtest=WithdrawalLifecycleIntegrationTest#expiredUndispatchedHoldIsReleasedOnceEvenWhileFrozenAndCannotSettle' \
    test >"$scratch/$stage.log" 2>&1
python3 scripts/ci/verify_expiry_trace.py target/surefire-reports/TEST-finwallet_api.funding.WithdrawalLifecycleIntegrationTest.xml
record "Verified completed independent expiry-worker SDK span with persisted release and restored caller context."

stage=full-maven-suite
maven_status=0
run_maven clean test || maven_status=$?
record "Full Maven exit status: $maven_status"
stage=report-enforcement
report_status=0
python3 scripts/ci/verify_reports.py target/surefire-reports | tee -a "$summary" || report_status=$?
if ((maven_status != 0)); then
    stage=full-maven-suite
    exit "$maven_status"
fi
exit "$report_status"

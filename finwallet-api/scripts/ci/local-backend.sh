#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."

# Stage only build, source and verification inputs. Maven clean stays off the developer's target.
root=$(pwd)
umask 077
work=$(mktemp -d "${TMPDIR:-/tmp}/finwallet-ci.XXXXXXXX")
pg=
redis=
cleanup() {
    for id in "$redis" "$pg"; do
        if [[ -n "$id" ]] && ! docker stop --time 5 "$id" >/dev/null; then
            printf 'Could not stop a disposable verification container: %s\n' "$id" >&2
        fi
    done
    if [[ -r "$work/evidence/summary.txt" ]]; then
        mkdir -p "$CI_DIAGNOSTICS_DIR"
        cp "$work/evidence/summary.txt" "$CI_DIAGNOSTICS_DIR/summary.txt"
    fi
    rm -rf -- "$work"
}
export CI_DIAGNOSTICS_DIR="${CI_DIAGNOSTICS_DIR:-$(mktemp -d "${TMPDIR:-/tmp}/finwallet-ci-evidence.XXXXXXXX")}"
mkdir -p "$CI_DIAGNOSTICS_DIR"
CI_DIAGNOSTICS_DIR=$(cd "$CI_DIAGNOSTICS_DIR" && pwd)
evidence=$CI_DIAGNOSTICS_DIR
trap 'CI_DIAGNOSTICS_DIR=$evidence; cleanup' EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

mkdir -p "$work/scripts"
cp -R "$root/pom.xml" "$root/mvnw" "$root/.mvn" "$root/src" "$work/"
cp -R "$root/scripts/ci" "$root/scripts/grant-runtime-privileges.sql" "$work/scripts/"

export CI_POSTGRES_PASSWORD
CI_POSTGRES_PASSWORD=$(python3 -c 'import secrets; print(secrets.token_urlsafe(32))')
pg=$(docker run --rm -d -p 127.0.0.1::5432 \
    -e POSTGRES_DB=finwallet_ci -e POSTGRES_USER=finwallet_ci_bootstrap \
    -e "POSTGRES_PASSWORD=$CI_POSTGRES_PASSWORD" \
    --health-cmd 'pg_isready -h 127.0.0.1 -U finwallet_ci_bootstrap -d finwallet_ci' \
    --health-interval 2s --health-timeout 3s --health-retries 15 postgres:15-bookworm)
redis=$(docker run --rm -d -p 127.0.0.1::6379 \
    --health-cmd 'redis-cli ping' --health-interval 2s --health-timeout 3s \
    --health-retries 15 redis:7.4-alpine)

wait_healthy() {
    local id=$1 name=$2 state deadline=$((SECONDS + 45))
    while ((SECONDS < deadline)); do
        state=$(docker inspect --format '{{.State.Status}}/{{.State.Health.Status}}' "$id") || break
        case "$state" in
            running/healthy) return ;;
            running/starting) sleep 1 ;;
            *) break ;;
        esac
    done
    printf '%s failed disposable-container readiness.\n' "$name" >&2
    return 1
}
wait_healthy "$pg" PostgreSQL
wait_healthy "$redis" Redis

export CI_POSTGRES_PORT CI_REDIS_PORT
CI_POSTGRES_PORT=$(docker port "$pg" 5432/tcp)
CI_REDIS_PORT=$(docker port "$redis" 6379/tcp)
CI_POSTGRES_PORT=${CI_POSTGRES_PORT#127.0.0.1:}
CI_REDIS_PORT=${CI_REDIS_PORT#127.0.0.1:}
printf 'Sanitized backend evidence: %s/summary.txt\n' "$evidence"
export CI_DIAGNOSTICS_DIR="$work/evidence"
cd "$work"
bash scripts/ci/backend.sh

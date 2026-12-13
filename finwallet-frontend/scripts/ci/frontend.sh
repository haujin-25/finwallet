#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."

: "${CI_DIAGNOSTICS_DIR:?Set a disposable diagnostic directory}"
umask 077
mkdir -p "$CI_DIAGNOSTICS_DIR"
summary="$CI_DIAGNOSTICS_DIR/summary.txt"
: > "$summary"
scratch=$(mktemp -d)
stage=environment
record() { printf '%s\n' "$*" | tee -a "$summary"; }
cleanup() {
    local result=$?
    if ((result != 0)); then record "Failed stage: $stage (exit $result)"; fi
    if [[ "${CI_KEEP_LOCAL_LOGS:-}" == 1 && "${GITHUB_ACTIONS:-}" != true ]]; then
        printf 'Private diagnostics: %s\n' "$scratch"
    else
        rm -rf -- "$scratch"
    fi
}
trap cleanup EXIT

# This is a clean-checkout gate. Vite must never discover developer overrides.
for file in .env .env.*; do
    if [[ "$file" != .env.example && ( -e "$file" || -L "$file" ) ]]; then
        record "Unexpected Vite environment file. Run the CI script in a clean checkout."
        exit 1
    fi
done
if [[ -e node_modules || -L node_modules || -e .output || -L .output ]]; then
    record "Existing dependencies or build output. Run the CI script in a clean checkout."
    exit 1
fi
isolated=(env -i "PATH=$PATH" "HOME=$HOME" CI=true VITE_USE_MOCK_API=false)
run() { "${isolated[@]}" "$@" >"$scratch/$stage.log" 2>&1; }

stage=install
run bun install --frozen-lockfile
record "Frozen Bun install passed."
stage=lint
run bun run lint --max-warnings=0
record "ESLint passed with zero warnings."
stage=types
run bun x --no-install tsc --noEmit
record "TypeScript passed."
stage=report-fixtures
run python3 -m unittest discover -s scripts/ci -p 'test_*.py'
record "Report verifier fixtures passed."

stage=vitest
earliest=$(python3 -c 'import time; print(time.time_ns() // 1_000_000)')
test_status=0
run bun run test --reporter=json "--outputFile=$scratch/vitest.json" || test_status=$?
report_status=0
python3 scripts/ci/verify_reports.py "$scratch/vitest.json" "$earliest" | tee -a "$summary" || report_status=$?
if ((test_status != 0)); then exit "$test_status"; fi
stage=report-enforcement
if ((report_status != 0)); then exit "$report_status"; fi

stage=release-build
run env NITRO_PRESET=node-server bun run build
record "Node release build passed without runtime upstream configuration."
stage=release-canary-build
run env NITRO_PRESET=node-server FINWALLET_API_BASE_URL=https://fw-ci-upstream-canary.invalid/api bun run build
record "Node release canary build passed."
stage=runtime
"${isolated[@]}" python3 scripts/ci/runtime.py | tee -a "$summary"

stage=release-mock-rejection
if run env NITRO_PRESET=node-server VITE_USE_MOCK_API=true bun run build; then
    record "Release build incorrectly accepted mock mode."
    exit 1
fi
grep -Fq 'Mock API mode is development-only' "$scratch/$stage.log"
record "Release build rejected mock mode."

stage=release-malformed-mock-rejection
if run env NITRO_PRESET=node-server VITE_USE_MOCK_API=yes bun run build; then
    record "Release build incorrectly accepted an unsupported mock flag."
    exit 1
fi
grep -Fq 'VITE_USE_MOCK_API must be true or false' "$scratch/$stage.log"
record "Release build rejected an unsupported mock flag."

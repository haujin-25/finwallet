# Feature 18.3 — Frontend CI verification

[FinWallet CI](../../.github/workflows/ci.yml) runs `Frontend regression` and `Backend regression` independently on Ubuntu 24.04. The existing main-branch push, pull request and manual-dispatch triggers apply to both. `Required verification` uses both dependency results and accepts only two successes. It runs even if a dependency fails or is skipped. Failed, skipped, cancelled and missing results cannot satisfy its shell check.

## Toolchain and isolation

The job pins Bun 1.4.4 and Node 22.16.0 using actions pinned to verified upstream commit SHAs. Node 22.16.0 is above the documented 22.12.0 minimum and supports exact monetary source-token inspection. Bun installs dependencies and runs scripts. Node runs the compiled TanStack Start server. The cache stores Bun package downloads keyed by OS, architecture, Bun version and `bun.lock`. Every run still uses `bun install --frozen-lockfile`. It does not cache `node_modules`, generated output or test evidence.

The script requires a clean checkout without existing dependencies, `.output` or Vite environment files other than `.env.example`. Git tracks the template, and both `.env` and `.env.local` are ignored. The template provides public live-mode settings and a loopback server-only URL for local development. The CI subprocess environment explicitly selects live mode and excludes shell overrides, local certificates and upstream settings. No genuine credentials were identified in the tracked frontend environment template.

## Static checks and test evidence

The script runs `bun run lint --max-warnings=0`, `bun x --no-install tsc --noEmit` and `bun run test --reporter=json --outputFile=<fresh-private-path>`. Vitest discovers the existing test and spec globs, runs non-interactively and uses its separate jsdom configuration without loading env files.

The [test policy](../../finwallet-frontend/scripts/ci/required-tests.json) identifies 144 required cases in 14 files by relative path and full Vitest name. The verifier reconciles per-case outcomes to reported totals and rejects missing files, malformed or duplicate evidence, stale timestamps, failed cases, skips and todos. It also requires a passing entry for every mandatory case. The report path is newly allocated for each run and lives outside the checkout. Adding other passing tests does not require a total-count change. Review the policy alongside renamed or replaced mandatory cases. Give parameterized cases distinct titles so each invocation can serve as evidence. Three test files received title-only changes for this reason.

| Coverage | Existing regression evidence |
| --- | --- |
| Authentication, account isolation and BFF security | `auth-session.test.ts` covers opaque sessions, upstream cookie validation, concurrent rotation and logout/account-switch races. `app-routing.test.tsx` covers route protection and live/demo routing. |
| Release policy and protected errors | `env-policy.test.ts` covers mock settings and upstream constraints. `diagnostics.test.ts` and `request-diagnostics.server.test.ts` cover sanitized diagnostics and request isolation. |
| Wallet, transfer and activity BFF contracts | `wallet.server.test.ts`, `transfer.server.test.ts` and `wallet-activity.server.test.ts` cover upstream responses, stale session checks, exact amount decoding and errors. `live-transfer.test.tsx` and `transfer.service.test.ts` exercise the live request and retry behavior. |
| Query coordination and presentation | `financial-queries.test.tsx` covers polling, visibility, cancellation, request deduplication, stale responses and scoped invalidation. `wallet-activity-list.test.tsx` and `balance-card.test.tsx` cover displayed balances, status, direction and pagination. |
| Monetary precision | `money.test.ts` and monetary BFF cases cover integer sen, safe source tokens, exact decimal strings and boundary rejection. |

## Production build and runtime

`NITRO_PRESET=node-server bun run build` must succeed without a runtime upstream. A second build with a synthetic server-only upstream canary checks that the hostname stays out of published browser assets. The runtime verifier uses the actual `node .output/server/index.mjs` artifact, fresh process environments and loopback HTTP probes to the local BFF. The configured upstream remains HTTPS. The public login route needs no upstream request or session cookie. The verifier checks its response for absence of the canary and session cookies. Invalid configurations must produce HTTP 500 with a request ID and the existing release diagnostic. The test bounds readiness and shutdown and terminates each process. Separate build attempts must reject both enabled mock mode and an unsupported truthy string with the expected policy messages.

The compiled probe covers the release entry point and guest behavior. The existing Vitest authentication cases cover cookie and session transitions. This phase does not exercise authenticated traffic through Spring or validate deployment topology.

## Local reproduction

Use a disposable clean checkout with the pinned Node and Bun on `PATH`, plus Bash and Python 3.

```sh
cd finwallet-frontend
export CI_DIAGNOSTICS_DIR=$(mktemp -d)
bash scripts/ci/frontend.sh
```

The script performs the frozen install, lint, types, report fixture checks, full Vitest report generation and verification, Node release builds and runtime-policy checks. To inspect raw logs locally, set `CI_KEEP_LOCAL_LOGS=1`. The GitHub artifact contains only the stage summary, structured report counts and allowlisted verification messages for 14 days. It excludes raw test JSON, test output, environment files, credentials and build artifacts.

## Verification results

| Command or check | Result |
| --- | --- |
| `bash scripts/ci/frontend.sh` | Passed in an isolated Git archive with a fresh home and empty local dependency state, on Bun 1.4.4 and checksummed Node 22.16.0. |
| `bun install --frozen-lockfile` | Passed. A disposable mismatch between `package.json` and `bun.lock` was rejected and left the lockfile unchanged. |
| `bun run lint --max-warnings=0` | Zero errors and warnings. |
| `bun x --no-install tsc --noEmit` | Passed. |
| `bun run test --reporter=json --outputFile=<fresh-private-path>` | 16 files, 155 tests. All passed with zero failures, skips or todos. |
| `python3 scripts/ci/verify_reports.py <report> <run-start-ms>` | Accepted 144 mandatory cases in 14 files. Copies of real evidence with a required file or case omitted, skipped or failed were rejected. |
| `python3 -m unittest discover -s scripts/ci -p 'test_*.py'` | 11 passed, including stale, duplicate, missing, malformed, failed, skipped and todo evidence and a legitimate increase in tests. |
| `NITRO_PRESET=node-server bun run build` | Both builds passed. The no-upstream build and canary build succeeded and browser assets excluded the canary. |
| `python3 scripts/ci/runtime.py` | Valid HTTPS returned 200. Missing or HTTP upstream, mock mode, unsupported truthy mock mode and a runtime downgrade attempt returned 500 with correlated release diagnostics. |
| Release build with `VITE_USE_MOCK_API=true` or `yes` | Both failed with the expected policy messages. |
| `actionlint .github/workflows/ci.yml`, shell syntax, `git diff --check` | Passed. The action pins were checked against their upstream release tags. |
| Aggregate shell simulation | Accepted success/success. Rejected failure, skip, cancellation or missing on either dependency. This exercised the actual shell expression locally. |
| `bash scripts/ci/backend.sh` | Reran with fresh disposable PostgreSQL and Redis. All 348 tests passed, with zero failures, errors or skips. The backend evidence verifier accepted all 24 mandatory suites. |

The local frontend run used macOS ARM64 with the exact pinned tool versions. Linux dependency installation and Actions scheduling still need the first hosted run.

## Hosted verification and rollback

Hosted execution, the required-check failure drill and branch protection remain pending. After authorized publication, run the workflow on a pull request and confirm both dependencies and the aggregate check. Exercise a failing frontend and backend check before configuring branch protection to require `Required verification` from GitHub Actions. Add `merge_group` if enabling a merge queue. Docker image and Compose verification remain later phases.

To roll back Feature 18.3, remove the frontend dependency and its result check from the aggregate at the same time as removing the frontend job. Keep the backend job and the established aggregate name. Never treat a rollback as evidence of frontend verification.

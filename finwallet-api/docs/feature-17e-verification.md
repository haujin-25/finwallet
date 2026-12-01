# Feature 17E final verification

## Executive summary

The final regression run covered the Spring Boot backend, HTTP gateway simulator, PostgreSQL, Redis, and TanStack Start. The supported live deployment uses one long-lived BFF process and an explicit HTTPS upstream.

**Verdict: ready to proceed to Feature 18 within the documented deployment scope.** No unresolved critical or high release blocker was identified in that scope. Retain the runtime and single-process constraints in deployment checks.

## Original audit findings

| Finding | Disposition | Evidence |
| --- | --- | --- |
| Formatting errors and Fast Refresh warnings | Resolved | ESLint reports zero errors and zero warnings. Shared variant and context modules preserve component behavior. |
| Carousel listener cleanup | Resolved | The unmount regression verifies removal of both listeners. |
| Clean builds could enable mock mode or fall back to local HTTP | Resolved | Frozen install and isolated builds omit developer overrides. Build guards reject mock and malformed flags. A compiled Node artifact rejects missing upstream, HTTP, and a mock runtime flag. |
| Raw errors and process-global error attribution | Resolved for the live BFF | Request scopes isolate interleaved diagnostics. Tests cover synthetic secret exclusion, fallback responses, preview telemetry removal and a failing log sink. Host diagnostics outside the request scope remain deployment-managed. |
| Discarded refresh credentials and local-only logout | Resolved for one BFF process | Session tests cover single-flight rotation, ambiguous renewals, logout and in-flight account changes. Spring integration tests cover expiry, replay, reset and suspension. |
| Multi-instance sessions and overlapping cookie changes | Intentionally deferred | The BFF store is process-local. An overlapping logout response can clear a newer browser cookie. The older server session cannot be restored by a late refresh. |
| Broad polling, duplicate refreshes and stale responses | Resolved | Query tests cover visibility, polling stop and cleanup, overlapping refresh triggers, cancellation, filter and page isolation, logout, and failed-refresh retention. |
| Monetary values beyond JavaScript's safe numeric range | Resolved | Public amounts preserve JSON numbers through the safe boundary and exact decimal strings above it. The BFF validates numeric source tokens. The concurrency regression confirms rollback at signed BIGINT capacity and unchanged reconciliation. |
| Legacy DTO duplication, unchecked assertions, and unused-code policy | Partially resolved | The live Spring adapters validate their schemas. Legacy mock and optional legacy browser contracts remain separate. Broader cleanup is deferred. |
| Reserved-balance presentation | Partially resolved | Live data validates posted, reserved and available balances. The overview displays posted and available amounts and does not separately label reserved funds. |

## Configuration and security

The tracked frontend environment file declares a public live-mode default. Secret environment files and the exported public Compose certificate are ignored. Example secret assignments are blank or placeholders. A signature scan of tracked content and non-ignored working sources found no private-key or common provider-token candidates. This is a scoped repository check, not a full history or entropy scan. The backend's local startup log is now ignored.

The guarded native settlement route stays disabled in Compose and requires explicit local deployment configuration and a loopback listener. The normal access-token default remains 900 seconds. The temporary shortened lifetime applies only to a dedicated verification container. The frontend uses the exported public certificate with Node trust configuration. No TLS bypass was used. The generated route tree was unchanged.

The session store is capped at 4,096 sessions per process. Expired entries are pruned on lookup and new login. An idle process can retain expired entries up to the cap. Restarting or replacing the process requires a new sign-in. The browser stores an opaque host-only HttpOnly session handle. Spring issues and validates credentials and remains authoritative for credential-version revocation, suspension, refresh reuse detection and wallet ownership. Temporary ambiguous renewal failures never cause automatic refresh-token reuse. Financial mutations are never automatically replayed by the application.

Diagnostic logs contain allowlisted event, operation, code, timestamp, request ID, duration and status fields. Synthetic secret and malformed error tests verify that raw values are excluded. Recognized Spring error messages are matched against an allowlist. Other Spring messages use the generic fallback. Changing the optional legacy browser API into a hardened live client remains outside this release.

## Monetary runtime

Node 22.12.0 is the minimum supported frontend Node runtime. The official checksummed binaries confirmed that Node 22.12.0 exposes the original numeric token to the JSON.parse reviver and Node 20.19.0 does not. The entire frontend suite and Node production build also passed on Node 22.12.0 from a frozen install. The verifier rejects rounded, fractional, and unsafe numeric tokens before the BFF accepts a DTO. Future mobile clients should handle the documented number-or-string representation. See the [monetary contract](monetary-contract.md).

## Quality baseline

| Check | Result |
| --- | --- |
| Full Maven regression with isolated PostgreSQL and Redis | 348 tests, 0 failures, 0 errors, 0 skipped. Includes 19 gateway integration tests. |
| `bun run lint` | 0 errors, 0 warnings |
| `bun run test` | 155 passed across 16 files on Node 23.6 and again on Node 22.12.0 |
| `bun x --no-install tsc --noEmit` | Passed |
| `bun run build` | Default production bundle passed |
| Frozen workspace, no developer environment overrides | `bun install --frozen-lockfile`, lint, tests, types and `NITRO_PRESET=node-server bun run build` passed |
| Release rejection | Invalid and mock build flags rejected. Compiled runtime returned 500 with a correlated configuration diagnostic for missing upstream, HTTP upstream and mock mode. Valid synthetic HTTPS configuration returned 200 without contacting an upstream. |
| `git diff --check` | Passed |

The backend test run used `./mvnw -o -Dmaven.repo.local=/tmp/finwallet-audit-maven test` with a dedicated PostgreSQL datasource, Redis port and the restricted runtime-role test enabled. The offline cache was local to the verification environment. See [testing](08-testing.md) for project test setup.

## Compose and reliability

The isolated project passed `docker compose config --quiet`, image builds and startup with healthy services. TLS initialization and both migration jobs exited successfully. The existing smoke test verified scoped PostgreSQL privileges, Redis, internal HTTPS, and a synthetic deposit and partial refund. The first smoke attempt timed out on an HTTPS read while the Maven suite was running. It passed after the services warmed and Maven completed. No test or application timeout was increased.

Two transfer component tests had timed out during a previous concurrent verification run. Neither failed in the final full frontend runs. Three consecutive isolated runs of `bun run test src/components/transfer/live-transfer.test.tsx` passed both tests each time. The tests use a controlled promise for the transfer and await DOM updates and query invalidation. The evidence is consistent with resource contention around the default deadlines. No shared-state or application race was reproduced, and the earlier timeout cause was not proven.

### Live browser regression

Chrome ran against `bun run dev:local` with the isolated backend's exported public certificate. Synthetic registration, login, unauthorized and invalid-credential rejection, and wallet and activity reads passed. A delayed gateway deposit appeared as Pending, then Completed at +RM 100.00 without a browser reload. A transfer submitted in the UI left the sender with RM 87.66 and the recipient with RM 12.34. An intentional identical replay at the API boundary returned the same reference. An unsafe numeric transfer input returned 400 and left wallet and activity responses unchanged.

Filtered pagination, expiry-driven renewal using a temporary 12-second access JWT, the opaque HttpOnly cookie, wallet and activity isolation after account switching, cross-tab logout, and rejection of a refresh attempt against the logged-out family passed. The normal Compose JWT lifetime was unchanged. Automated query tests cover terminal polling stop, hidden-tab suspension, focus and manual refresh coalescing, stale-data notices and cancellation. Browser API request counts were not measured.

In a separate synthetic account in the isolated project, the gateway settled 9,007,199,254,740,992 sen. The decimal string survived the gateway, Spring, the BFF and server-function serialization and displayed as RM 90,071,992,547,409.92 in both the wallet and activity. Administrator reconciliation after the live operations returned `PASS` with `discrepancyCount: 0`.

The browser walk-through used a temporary local harness. The committed Compose smoke test and integration suites are the repeatable automated gates. No application code, schema, historical ledger entries or normal development databases were changed during verification.

## Files updated

- Root `CHANGELOG.md` records the verification.
- Backend `.gitignore` excludes the local startup log.
- `docs/feature-17e-verification.md` and `docs/monetary-contract.md` record results and the Node requirement.
- Frontend `README.md` documents the Node build target, and `src/services/README.md` describes unified activity and pagination.

## Feature 18 gates

- Use Node 22.12.0 or a newer supported LTS, Java 21, and a frozen Bun install.
- Run lint with zero warnings, frontend tests, TypeScript checks, and production builds. Exercise clean build and runtime rejection paths.
- Run the complete Maven suite with PostgreSQL and Redis. Keep runtime privilege and gateway tests enabled and report skips explicitly.
- Build Compose images and run the isolated HTTPS smoke and browser regressions after readiness. Sequence load-heavy jobs or allocate sufficient resources.
- Check credentials and generated artifacts before publishing. Deploy the BFF as one long-lived Node process until shared session storage and distributed refresh coordination are designed.

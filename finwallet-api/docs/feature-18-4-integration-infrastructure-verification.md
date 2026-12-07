# Feature 18.4 — Integration infrastructure verification

Features 18.2 and 18.3 already made backend and frontend verification mandatory. This phase reuses the existing service containers, bootstrap sequence, grant scripts, report verifiers and frontend release gate. It adds a disposable local backend launcher, hardens PostgreSQL connection isolation and adds tests for upgrades of the two existing Flyway histories.

## Infrastructure inventory

| Environment | Services and configuration | Initialization, readiness and ownership |
| --- | --- | --- |
| Native backend development | Java 21, Maven Wrapper, PostgreSQL 15. The default local connection uses `finwallet` and `finwallet_user`. Redis 7.4 and SMTP are configured separately where relevant. See [setup](01-getting-started.md) and [configuration](02-configuration.md). | The developer owns service lifecycle, database provisioning and cleanup. The application migrates the local database unless configured for split migration and runtime roles. A successful startup alone does not exercise real Redis rate limiting. |
| Local backend regression | Recommended launcher uses new PostgreSQL 15 and Redis 7.4 containers, random loopback ports, `finwallet_ci`, a bootstrap login and distinct fixture/runtime logins. Manual Maven testing can use a separate expendable database. | The launcher stages source and build inputs in a temp directory, waits for container health and invokes the same backend script as CI. The script uses both opt-ins. The launcher stops only the container IDs it created and retains the sanitized summary. Normal development data, services and build output stay outside the run. |
| GitHub backend regression | PostgreSQL 15 and Redis 7.4 service containers on an Ubuntu runner, with dynamically assigned host ports. Temurin 21.0.13 and Maven Wrapper 3.10.1. Configuration is explicit in the [workflow](../../.github/workflows/ci.yml). | GitHub owns the containers and their teardown. Health gates and host connectivity checks precede Flyway and runtime grants. `FINWALLET_TEST_RUNTIME_ROLE` and `FINWALLET_TEST_REDIS_PORT` are required by the CI script. Maven cleans its reports before the complete suite. |
| Local frontend verification | Bun 1.4.4 and Node 22.16.0 for parity with CI. Vitest uses mocks and jsdom. The compiled Node BFF runs briefly on random loopback ports. | Use a fresh checkout without `.env`, `.env.local`, `node_modules` or `.output`. The script performs the frozen install, report check and runtime checks and stops each Node process. No database, Redis, gateway or SMTP is needed. |
| GitHub frontend regression | Same toolchain and script, fresh checkout, dependency-download cache. No service containers. | The runner owns the workspace. CI enforces all mandatory Vitest cases and release checks and retains only the sanitized summary. |
| Compose development | PostgreSQL 15 databases `finwallet` and `gateway`, Redis 7.4, API, standalone gateway and TLS initializer. The migration/runtime pairs are `finwallet_migrator` / `finwallet_runtime` and `gateway_migrator` / `gateway_runtime`. Local settings come from the ignored Compose environment. | Initializers create roles on new volumes. TLS and separate migration/grant jobs complete before the application containers start. Runtime readiness uses the real service connections. The developer owns the Compose project lifecycle and persistent volumes. See [Compose development](docker-compose.md). |
| Maven gateway tests | Spring random HTTP port and a test-owned gateway on loopback. It uses a randomly named provider schema in the same disposable PostgreSQL instance and performs real simulated authentication and settlement. | The fixture migrates the schema, starts the gateway without its automatic delivery thread and explicitly drives delivery. Gateway and client are closed and the schema is dropped after each case. No deployed gateway, real provider or provider credentials are required. |

## Requirement disposition and findings

| Requirement | Disposition | Evidence or remaining work |
| --- | --- | --- |
| PostgreSQL and Redis jobs, role separation, mandatory opt-ins and reports | Already satisfied | The existing workflow and scripts provision both services and enforce the aggregate gate. The frontend and backend verifiers retain missing, incomplete, stale and skip rejection. |
| Local parity and PostgreSQL readiness | Implemented | The local launcher reuses `backend.sh`. PostgreSQL subprocesses use a controlled environment so libpq overrides such as `PGHOSTADDR` cannot redirect a connection. An authentication error is distinguished from a connection error without printing raw errors. A nonempty fixture schema is rejected in the initialization transaction. |
| Upgrade verification | Implemented | Separate synthetic schemas exercise backend V17 to current and gateway V1 to current. A funding instruction and a queued gateway event survive their upgrades. Each migrated schema validates and an immediate rerun applies zero migrations. |
| Runtime privileges | Implemented | The existing tests already exercise registration, login, transfer posting and activity through `SET LOCAL ROLE`. They require SQLSTATE `42501` for forbidden financial-history writes, role changes, Flyway history changes and DDL. This phase adds a denial check for altering an existing wallet table. The grant script and legitimate update privileges remain unchanged. |
| Redis isolation | Already satisfied | Both jobs' complete backend runs use new Redis instances. Dedicated limiter/recovery contexts use UUID namespaces and the general contexts use the test configuration namespace. Rate counters expire by TTL. No Redis flush or blanket key deletion is used. |
| Gateway lifecycle | Already satisfied for serial suites | Request timeouts and per-test teardown are in place. The reserve-then-bind loopback port has a small race, including when a test restarts the provider. No collision was reproduced in the verified execution model. Refactor only if contention reproduces a failure. |
| Deployed roles, image/topology, browser E2E | Deferred | Owner-driven Maven fixtures use DDL and fault injection. The runtime role is tested inside database transactions. A separate deployed connection identity, TLS and end-to-end browser behavior require Features 18.5 and 18.6. |
| Hosted run, required-check drill, branch protection | Deferred | Local evidence and static validation cannot establish runner behavior or branch rules. These require authorized hosted execution and repository configuration. |

| Finding | Severity | Impact and status |
| --- | --- | --- |
| CI-02 local target ambiguity | High | Inherited libpq routing could resolve a different PostgreSQL target despite loopback arguments. The CI script now supplies an allowlisted connection environment and rejects preexisting application schema state. The launcher owns and cleans up fresh container IDs. Deployed restricted identity coverage remains required. |
| CI-04 provider port handoff | Medium | A separate process could take the port between selection and bind. Serial Maven testing and isolated CI runners reduce exposure. Preserve the established restart semantics pending a reproducible collision. |
| CI-04 gateway request timeout | Medium | The first full run, while other local verification was active, hit the existing HTTP deadline while seeding a deposit against Spring in `contradictoryRefundEvidenceCannotUndoPosting`. The evidence gate rejected that run. A serial repeat on fresh services passed all gateway cases. Contention is plausible but unproven. No retry or increased timeout was introduced. |
| CI-06 previous-version data coverage | Medium | Clean migrations alone could miss upgrade-dependent problems. Synthetic backend and gateway upgrades now provide mandatory test evidence. Deployment-specific upgrade timing and previous deployed grants remain outside this check. |
| BFF readiness semantics | Medium | A listening production process can reject every application request when the runtime upstream is misconfigured. A TCP-only probe is insufficient for application readiness. The existing compiled release check requires a successful HTTP response under valid configuration and correlated HTTP 500 under invalid configuration. Deployment readiness should also verify upstream connectivity when that topology is available. |

## BFF boundary

The production server opens its listener before configuration is checked. Its request wrapper validates configuration before handing the request to TanStack Start. Missing or HTTP upstream, production mock mode and malformed mock values fail with a generic 500 and a correlated diagnostic. This applies before protected routing or financial server functions can reach Spring. A successful public request under a synthetic HTTPS URL verifies release configuration, without establishing upstream health, TLS trust to a deployed backend or a valid financial session. Existing unit tests check cookie/session isolation. The compiled verification checks that a synthetic server-only hostname stays out of public assets and the response. No BFF application behavior was changed.

## Local reproduction and failure handling

From the backend directory with Bash, Java 21, Python 3, PostgreSQL client tools and a running Docker engine:

```sh
bash scripts/ci/local-backend.sh
python3 -m unittest discover -s scripts/ci -p 'test_*.py'
```

The launcher prints the location of its sanitized summary. Use `CI_DIAGNOSTICS_DIR` to choose a destination or `CI_MAVEN_REPOSITORY` to reuse a writable dependency cache. It waits up to 45 seconds for each container to become healthy following creation. The shared script uses bounded PostgreSQL connect, statement and lock timeouts and Redis PING. Initialization or verification failures return nonzero and cleanup still runs. A developer may retain restricted raw logs with `CI_KEEP_LOCAL_LOGS=1`. Use [the frontend guide](feature-18-3-frontend-ci-verification.md) for its isolated verification command.

## Verification

| Command or check | Local result |
| --- | --- |
| `bash finwallet-api/scripts/ci/local-backend.sh` | Serial rerun passed **350 tests**, zero failures, errors or skips. The script initialized an empty PostgreSQL 15 instance, applied 18 backend migrations and the existing grants, and verified all 25 mandatory suites (187 methods). Maven `clean test` took 1 min 56 sec. |
| Database and Redis suites | Both upgrade tests and both restricted-role tests passed. All 8 Redis limiter tests, 7 password recovery tests and 19 gateway cases passed. Gateway fixtures also applied both migrations to clean schemas. |
| `bash scripts/ci/frontend.sh` in a clean checkout | Frozen Bun install, lint with zero warnings, TypeScript, **155 Vitest tests in 16 files** and 144 mandatory cases passed. Zero failures, skips or todos. Both Node builds and release checks passed. |
| Compiled BFF transfer route | Separate loopback `POST /transfer` requests with a synthetic invalid session handle received correlated 500 responses under absent upstream, HTTP upstream and production mock settings. No valid financial session or external upstream was used. |
| Unavailable PostgreSQL / Redis, wrong PostgreSQL password | Refused ports and incorrect disposable credentials each returned nonzero before fixture initialization. The authentication case reported authentication, distinct from the connection case. |
| Initialization against a nonempty disposable database | A synthetic table prevented bootstrap. Inspection confirmed the table remained and fixture role creation did not occur. |
| Missing runtime privilege | In a scratch copy only, appended a revoke of runtime INSERT on `ledger_entries` after the grants, then ran `clean -Dtest=RuntimePrivilegesIntegrationTest test` with the same bootstrap path. The normal transfer failed on PostgreSQL permission denial for `ledger_entries` (2 tests, 1 failure). |
| Report failure handling | Backend evidence rejected the failed gateway case on the first full run. The frontend verifier rejected an absent report. The 13 backend and 11 frontend verifier fixtures passed. |
| `actionlint .github/workflows/ci.yml`, shell syntax and `git diff --check` | Passed. The existing workflow configuration was preserved. |

## Rollback

The local launcher is optional. Removing it does not change GitHub Actions or Compose. Retain the existing CI bootstrap, Redis opt-ins and report gate if reverting a local launcher change. If reverting upgrade tests, update their specific policy entries with the same change and restore equivalent upgrade coverage before calling the backend gate complete. No production migrations, application permissions or deployment settings changed.

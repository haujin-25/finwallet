# Feature 18.6 — Deployment smoke verification

[FinWallet CI](../../.github/workflows/ci.yml) adds **Deployment topology verification** and requires it alongside backend, frontend and image verification. The job waits for the image gate, then rebuilds the existing Compose targets from the same workflow revision and compiles the existing Node BFF with the pinned Bun and Node versions. GitHub jobs have separate filesystems and Docker daemons. Rebuilding avoids transferring multi-hundred-megabyte image archives, registry access for publishing and credential-bearing artifacts. The cost is a second cold image build on a separate runner. The job uses that runner's BuildKit cache across the four Compose services, including the shared migrator target.

## Topology

```mermaid
flowchart LR
  FF["Playwright Firefox · temporary CA"] -->|HTTPS · random loopback port| BFF["Production Node BFF · single process"]
  BFF -->|HTTPS · Compose public certificate| API["Spring backend · finwallet_runtime"]
  API <-->|"Internal HTTPS · simulator auth / signed callbacks"| GW["Simulator · gateway_runtime"]
  API --> PG["PostgreSQL 15 · finwallet"]
  API --> R["Redis 7.4"]
  GW --> GP["PostgreSQL 15 · gateway"]
  MIG["Separate one-shot Flyway migrators"] --> PG
  MIG --> GP
  TLS["One-shot local TLS initializer"] --> API
  TLS --> GW
```

PostgreSQL and Redis initialize on separate project-owned networks. The backend and gateway have an internal payments network, separate data networks and read-only TLS/key mounts. The initializer generates synthetic keystores and a public trust bundle. The backend binds 8080 and is published on a random loopback port for verification. Gateway HTTPS 8090 stays internal. The two migrators use schema-owning identities, apply Flyway and install existing grants before serving processes start. Redis is private to the backend and uses ephemeral counters. Mailpit is optional in the development topology and is excluded from this smoke.

The frontend remains a host Node artifact. Nitro's built-in TLS listener is bound to loopback and uses a newly generated test certificate. The harness imports its CA into a disposable Firefox NSS profile via `certutil`. Node trusts Spring through the exported Compose public certificate using `NODE_EXTRA_CA_CERTS`. The browser calls the BFF and has no direct Spring dependency. No system trust store, production key, TLS bypass, production proxy or frontend image is introduced.

PostgreSQL data and TLS state use disposable writable volumes. JVM processes retain their ordinary temporary filesystem access and do not write the read-only TLS mounts. The BFF needs writable temporary storage during the harness run. Its session state is process-local. Service readiness is distinct from liveness. Compose health checks cover PostgreSQL, Redis, and the backend/gateway dependency paths. The compiled BFF is probed over verified HTTPS for an actual response, since a listening process can reject misconfiguration at request time. Authenticated browser operations then establish real upstream connectivity.

## Evidence and safeguards

- **Identity and startup** require both database and Redis readiness, healthy applications, successful TLS initialization and migration exits. The script authenticates as each configured runtime and migration login. It inspects deployed Spring connections in PostgreSQL's activity view after financial posting. DDL and protected history mutations must return SQLSTATE 42501. The existing grants and migrations remain the authority.
- **API** reuses the existing deposit/refund smoke, then verifies synthetic wallet creation, invalid and unauthenticated rejection, gateway settlement, replay of the canonical signed event, activity isolation, transfer and idempotency, conflicting requests and insufficient funds. Database queries inspect journal legs and exact minor units. A synthetic administrator is provisioned in the disposable database by the migration role for the authorized reconciliation APIs.
- **Browser** runs Playwright 1.65.2 Firefox against the real compiled BFF. It checks a protected redirect, login and wallet balance, cookie attributes and absence of an exposed token, a UI transfer and history, backend family revocation on logout, and isolation after signing in as the recipient. The optional dependency lives in its own locked smoke package. There are no browser retries, mocked primary API responses, traces, videos or screenshots.
- **Restart** runs both migrators again, restarts the ordinary backend and gateway services, compares both histories and verifies committed balances and zero reconciliation discrepancies.
- **Evidence gate** requires all three distinct browser completion markers exactly once. API assertions, restart and reconciliation run in a single ordered process. The runner also requires cleanup success. Missing artifacts, missing or duplicate browser cases, nonzero subprocess status and failed assertions propagate to the deployment job. The aggregate gate requires four successes.

The orchestrator generates a unique project, private environment and BFF certificate files, and a Compose override selecting the requested architecture only for the application images. Infrastructure uses the engine's native images. It removes only that project's containers, volumes, networks and locally generated image tags on success, failure or a supported interrupt. It verifies no labelled containers, volumes or networks remain. A forced process kill or daemon outage can prevent teardown. In that case, inspect the affected test project before manually removing its resources. Normal local databases and volumes are outside this run.

The artifact contains only named phases, elapsed startup time, service health/exit codes, and synthetic balance or assertion summaries. Raw logs, DB dumps, secrets, private keys, cookies and browser output are excluded. The local opt-in `CI_KEEP_LOCAL_LOGS=1` stores private diagnostics outside the repo. Hosted retention is 14 days.

## Reproduction

From a clean checkout with Docker Compose, Python, OpenSSL, Node 22.16.0, Bun 1.4.4 and NSS `certutil` on `PATH`. On macOS, Homebrew supplies `nss` and its `bin` directory. On Ubuntu, the package is `libnss3-tools`.

```sh
(cd finwallet-frontend && bun install --frozen-lockfile &&
  env -i "PATH=$PATH" "HOME=$HOME" CI=true VITE_USE_MOCK_API=false NITRO_PRESET=node-server bun run build)
export PLAYWRIGHT_BROWSERS_PATH="$(mktemp -d)"
(cd finwallet-api/scripts/ci/browser && bun install --frozen-lockfile &&
  node node_modules/playwright/cli.js install firefox)
export CI_DIAGNOSTICS_DIR="$(mktemp -d)"
python3 finwallet-api/scripts/ci/deployment_smoke.py \
  --platform linux/arm64 --artifact finwallet-frontend/.output/server/index.mjs
```

Use `linux/amd64` on the hosted runner or an AMD64 engine. The GitHub installer adds Firefox's Linux OS dependencies. Local verification has no production network or provider requirement. Package and image downloads need accessible registries.

## Verification results

The clean frontend build used `bun install --frozen-lockfile` and `NITRO_PRESET=node-server bun run build` on Node 22.16.0 and Bun 1.4.4. The final `python3 finwallet-api/scripts/ci/deployment_smoke.py --platform linux/arm64 --artifact <clean-node-entrypoint>` run exited 0 on macOS ARM64 with Docker Desktop. Startup, migration and privilege checks took 69.2 seconds. The workflow targets native Linux AMD64, which was not available locally. Application source, migrations, grants and existing regression jobs did not change. The 350 Maven and 155 Vitest results remain evidence from earlier phases, and the full regression suites were not rerun for this harness-only change.

| Scenario | Expected and observed local evidence |
| --- | --- |
| Fresh service initialization | Both PostgreSQL instances, Redis, backend and gateway healthy. TLS and both one-shot migrators exited 0. |
| Actual runtime role | `pg_stat_activity` showed the backend pool using `finwallet_runtime` after real financial posting. Both runtime credentials were restricted. Unauthorized DDL, ledger/payment deletion and audit/history changes returned SQLSTATE 42501. |
| Gateway authentication and deposit replay | Invalid bearer returned 401 over internal HTTPS. The signed deposit posted 1,000 sen. Canonical evidence replay left one receipt, two 1,000-sen ledger legs and net-zero journal movement. |
| Existing simulator refund | A separate 1,000-sen deposit and 250-sen partial refund left 750 sen. |
| API transfer and visibility | Two wallets started at zero. A 200-sen transfer left 800/200 sen and two balanced ledger legs. An identical replay returned the same reference. A conflicting replay and insufficient funds were rejected without additional postings. The other user could not read the sender's deposit. Both users saw the expected transfer direction. |
| Node BFF and Firefox | Valid compiled BFF served the login route over trusted HTTPS. Missing or HTTP upstream and production mock mode returned correlated 500s. Playwright 1.65.2 with Firefox 159.0 passed all three scenarios in the final run with zero failures, skips or automatic retries. The 125-sen UI transfer left 675/325 sen and four balanced transfer legs across both journals. The BFF cookie stayed Secure and HttpOnly, no direct Spring request occurred, and logout revoked its backend family. |
| Restart and reconciliation | Both deployed migrators reran. Docker reassigned the port, the trusted readiness probe used the new endpoint, and both histories and the 675/325 sen balances survived restart. Administrator reconciliation returned `PASS` with zero discrepancies. |
| Cleanup | The complete and failed disposable runs removed their project-owned containers, volumes and networks. The final run removed the locally generated image tags. |
| Negative checks | A missing artifact, empty/partial/duplicate/unexpected browser evidence, and an actual failed browser setup were rejected. In a separate project an invalid migrator target exited 2 and blocked backend startup. The local aggregate shell simulation rejected each failure, skip, cancellation and missing dependency. |
| Static checks | `actionlint`, `node --check`, `python3 -m py_compile` and `git diff --check` passed. |

### Reliability findings

An initial AMD64 attempt selected an AMD64 platform for infrastructure as well as application images. Docker rejected a cached ARM64 TLS helper. The harness now targets application images separately. The mixed-platform attempt initialized the infrastructure but the emulated backend did not become healthy. Native ARM64 initialized and completed API smoke in repeated fresh projects. One other native attempt exceeded startup readiness while Spring was still initializing. No gateway or business-operation deadline was raised.

Two native repeats hit the existing eight-second HTTP read deadline after healthy startup. One stopped during registration in the original smoke. The other stopped during the representative financial API smoke after verified deposit settlement. Both failed the gate and cleaned up. The registration attempt coincided with a backend Redis rate-limiter fallback warning even though Redis readiness had passed. The underlying cause is unproven. There are no automatic mutation retries. The harness emits the static operation category for future read-deadline failures, without exposing payment or account references.

Harness bring-up exposed local test setup issues. The default OpenSSL root extensions duplicated CA fields, Firefox enterprise policy did not import the CA on the local runner, and the public HTML route rejected a JSON Accept header. Explicit CA extensions, chain verification, an isolated NSS certificate database and HTML negotiation resolved those failures. Cold NSS initialization also exceeded its original 5-second tool deadline. An initial restart probe was too early. A targeted probe then found that the old loopback endpoint refused connections even after both services were healthy. Docker metadata confirmed that the published port changed across restart. The smoke now waits for both health checks within the same 180-second readiness budget as initial startup and rediscovers the port before probing persisted state.

## Rollback and limitations

Revert the deployment job and its aggregate dependency together. Preserve the backend, frontend and image gates. Keep the existing standalone Compose smoke as an independent developer command. Hosted run, required-check failure drill, branch protection and vulnerability assessment remain pending. No automatic deployment, registry publishing or infrastructure provisioning was implemented. The gateway timeout finding from Feature 18.4 remains open.

# Feature 18.1 — CI/CD repository audit and implementation plan

## Repository assessment

The Git root contains `finwallet-api/`, `finwallet-frontend/` and the shared [changelog](../../CHANGELOG.md). It contains no GitHub Actions workflow, frontend Dockerfile, or browser E2E runner. This audit uses the implementation at `3d0ce63` and the [17E verification report](feature-17e-verification.md) as historical evidence. GitHub settings such as branch protection, runner quotas and merge queue enablement were outside the local audit.

| Area | Observed implementation |
| --- | --- |
| Backend | One Maven project, Java 21 and Spring Boot 4.1.2. The executable script-only wrapper pins Maven 3.10.1. Surefire runs tests in the ordinary `test` lifecycle. No separate Failsafe execution or Testcontainers dependency is configured. See [POM](../pom.xml) and [wrapper configuration](../.mvn/wrapper/maven-wrapper.properties). |
| Database | PostgreSQL 15 in Compose. Backend Flyway V1–V18 and gateway Flyway V1–V2 have separate histories. Compose initializes databases, runs Flyway with migration owners and installs explicit grants before restricted processes start. See [roles](database-runtime-roles.md) and [Compose](../compose.yml). |
| Gateway | Independent HTTP process launched from the same packaged JAR using the gateway entry point. Separate database, durable events, signed webhooks and authenticated provider API. Integration tests start the real gateway implementation over loopback with a separate schema in the disposable test database. |
| Auth and mail | Spring owns JWT, refresh rotation/reuse and password-reset revocation. Redis backs auth rate limiting with a bounded fallback. GreenMail uses an ephemeral loopback port in the recovery suite. [Mailpit](../compose.mailpit.yml) is optional for local development. Baseline Compose smoke does not traverse SMTP. |
| Frontend | React 19 and TanStack Start with Vite, Vitest/jsdom and Bun lockfile. Live server functions use a single-process Node BFF with an in-memory session store and opaque HttpOnly handles. Node 22.12.0 is the documented minimum for exact monetary decoding via JSON reviver source tokens. A release needs an explicitly configured HTTPS Spring URL at runtime. |
| Containers | Multi-stage Dockerfile builds backend, gateway and migrator targets; Compose starts two Postgres instances, Redis, and a TLS initializer. App targets run as UID 10001. TLS SANs include service names, localhost and loopback. Backend host port is loopback-bound. See [Dockerfile](../Dockerfile) and [startup guide](docker-compose.md). |

Documentation drift includes the frontend README's description of a bearer token originating in the session cookie. The cookie now carries an opaque handle. [Frontend engineering notes](../../finwallet-frontend/AGENTS.md) still refer to transfer-history queries and give a local HTTP upstream example without stating the production HTTPS requirement alongside it. The [testing guide](08-testing.md) omits the two opt-in variables for real Redis and restricted-role coverage. The engineering rules list Testcontainers as part of the intended stack, while the present tests use externally provisioned services.

## Test inventory and execution conditions

| Test group | Current execution and prerequisites |
| --- | --- |
| Backend unit and MVC | JUnit/Mockito and focused MVC tests, including `AuthServiceTest`, `JwtServiceTest`, `TransferServiceTest`, `TransferControllerValidationTest`, `FundingControllerTest`, `FundingSettlementServiceTest` and dev-funding guards. No running database for those cases. Keep Surefire discovery authoritative. |
| Spring/PostgreSQL | `@SpringBootTest` suites including the context smoke, auth, audit, wallet, transfer, reconciliation, admin, funding and risk. Explicit `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME` and `SPRING_DATASOURCE_PASSWORD` keep the job off the application's local defaults. Use an expendable database. The fixture principal needs Flyway DDL, temporary constraints and triggers, fixture writes/deletes, and schema creation for the gateway. |
| Redis | `AuthRateLimitIntegrationTest` and two recovery methods are conditional on numeric `FINWALLET_TEST_REDIS_PORT`. Also set `REDIS_HOST` and `REDIS_PORT` for application contexts, since otherwise they can reach the default endpoint or degrade into local fallback. Redis clients in the dedicated limiter test connect to loopback. |
| Runtime-role tests | `RuntimePrivilegesIntegrationTest` is conditional on a syntactically valid `FINWALLET_TEST_RUNTIME_ROLE`. Apply Flyway and the existing grants before the run. The fixture login must be able to `SET LOCAL ROLE` to that restricted role without granting ownership to the restricted login. |
| Gateway | `ExternalGatewayIntegrationTest` uses Spring random port, a loopback gateway server and a per-test provider schema. Its reserve-then-bind port selection can race with another local process. No real gateway or external HTTP network required. |
| Financial concurrency | `TransferConcurrencyTest`, risk, reversal, provider confirmation, refund and withdrawal cases create their own concurrency through executors and transactions. Keep suite execution serial per data-services instance. DDL fault injection, shared tables, reconciliation snapshots and default Redis namespaces make whole-suite parallelism against one database unsafe. No explicit inter-class method order was found or should be assumed. |
| Authentication and security | `AuthIntegrationTest`, `SecurityIntegrationTest`, `RefreshSessionIntegrationTest`, `PasswordRecoveryIntegrationTest`, `AuthRateLimitIntegrationTest`, `RuntimePrivilegesIntegrationTest` and admin/dev-funding authorization cases. The recovery integration suite injects an ephemeral GreenMail SMTP address. |
| Frontend unit and integration | `bun run test` invokes Vitest run mode, with jsdom and env-file loading disabled by `vitest.config.ts`. Tests exercise monetary conversion and decoders, policy, diagnostic isolation, BFF sessions, transfer and wallet UI, routing, polling and pagination. They are not live browser E2E tests. |
| Production and smoke | Vite builds the Node artifact with `NITRO_PRESET=node-server bun run build`. [Compose smoke](../scripts/compose-smoke.py) uses Python's standard library, restricted database identities, Redis, trusted TLS, a synthetic deposit and a partial refund. It exercises the backend API directly. |

Dependency acquisition and image builds require package registries or pre-populated caches. The inspected test endpoints use local services or doubles. Existing conditional skips can produce green Maven runs without critical checks. A Maven build inside the Dockerfile deliberately skips tests and cannot substitute for the Maven regression job. CI should check fresh Surefire XML for failures, errors, skips and execution of named critical suites. A passing smoke step must have a successful process exit and observed financial assertions.

## Baseline verification

| Command or check | Result |
| --- | --- |
| `bun run lint --max-warnings=0` | Passed, zero errors and warnings. |
| `bun run test` | 155 passed across 16 files on Bun 1.4.4 and Node 23.6.0. |
| `bun x --no-install tsc --noEmit` | Passed. |
| `NITRO_PRESET=node-server bun run build` | Passed locally and from a Git archive of HEAD with `bun install --frozen-lockfile`. The archive excluded ignored local environment files. |
| `VITE_USE_MOCK_API=true NITRO_PRESET=node-server bun run build` and the same command with `yes` | Both failed as expected with an explicit mock-mode or malformed-value error. |
| `node .output/server/index.mjs` | Clean Node artifact returned 500 for absent upstream, HTTP upstream and a mock runtime flag, and 200 with a synthetic HTTPS upstream on the public route. No upstream request was made. |
| `./mvnw -B -Dmaven.repo.local=/tmp/finwallet-audit-maven test` | **348 tests, 0 failures, 0 errors, 0 skipped**, including 19 gateway, 8 Redis rate-limit, 7 recovery, and 2 runtime-role cases. Maven reported 1 min 56 sec. |
| `docker compose --env-file .env config --quiet` and the same command with `-f compose.yml -f compose.mailpit.yml` | Both passed. Current image builds, full Compose smoke and live browser replay were not run. Feature 17E's prior results remain historical evidence. |
| `git diff --check` | Passed. |

The backend baseline used Java 21.0.13, disposable PostgreSQL 15 and Redis 7.4 containers with random loopback ports, a fixture database and both opt-in variables. `FinwalletApiApplicationTests` passed separately to initialize the schema. The grant script installed a distinct restricted login before the full run. Both disposable containers were removed afterward. An initial offline attempt hit a home-cache write lock. A second offline attempt found the Spring Boot parent absent from the temporary cache. Neither started tests. The online rerun resolved the dependency and passed.

## Repository security review

The tracked-file list contains only the two `.env.example` files among environment files. Both contain public settings, blanks and development placeholders. The ignored local frontend `.env` is therefore no longer a tracked live-mode switch. The live default comes from application policy and the clean build succeeds without local overrides. Static checks found no tracked key/certificate artifacts or common private-key, GitHub-token or access-key signatures. The limited Git history signature search likewise returned no candidate paths. This was a pattern and configuration inspection, with no complete entropy scan, external credential validation or review of remote-only refs.

Production JWT and gateway credentials come from environment configuration. SMTP credentials are optional for the local catcher. Test signing material is dedicated to test resources and excluded from Docker build inputs. The Dockerfile has no secret build arguments. Its allowlist includes Maven inputs, main source and scoped migration/grant scripts, excluding local environment files, Docker keys, test resources, target output and logs. Compose generation puts private keys in named volumes and exports only public material for trust. `git check-ignore` confirmed coverage for the backend local environment, frontend local overrides and the generated Compose public certificate.

Future CI should generate throwaway values on the runner, mask them and store them in a mode-0600 temp file outside the workspace. Add only public certificates to runner trust. Exclude full `docker inspect`, expanded Compose YAML, environment dumps, credentials, cookies and raw auth responses from artifacts. Surefire XML can embed environment-derived system properties or logs. Inspect and redact using allowlisted fields before upload.

## Findings

| ID | Severity | Evidence and impact | Remediation and phase |
| --- | --- | --- | --- |
| CI-01 | High | Redis and runtime grants are conditionally skipped in the classes identified above. Green status can omit rate-limit, password recovery and financial-history privilege regressions. | 18.2/18.4. Provision both services and roles. Require zero skips in the full job and explicit named-class execution. Exercise missing-infrastructure failure. |
| CI-02 | High | Spring defaults point to a local database; tests modify schema and persisted records. Broad fixture grants also differ from restricted runtime behavior. | 18.2/18.4. Require a disposable database, owner/fixture permissions for the full suite, and a separate restricted-runtime lane with the actual Compose grants. |
| CI-03 | High | The backend Docker build suppresses tests, and the existing Python smoke does not load the BFF. A green image build or API smoke can miss a broken compiled frontend/runtime contract. | 18.3/18.5/18.6. Independently require Maven, real Node artifact startup, and a synthetic frontend-to-Compose check. |
| CI-04 | Medium | Shared fixture tables and Redis namespaces, socket reservation, and historical timeouts complicate parallelism. Feature 17E’s isolated reruns passed, with contention suspected and no demonstrated cause. | 18.2/18.4. One suite per database, serial classes, readiness probes, collect timings and relevant logs. If a collision is reproduced, bind the gateway directly to an ephemeral port in the fixture. |
| CI-05 | Medium | `pom.xml` and wrapper pin versions, but the wrapper has no distribution checksum and image tags and apt resolution are mutable. `package.json` does not pin the Bun or Node binaries. | 18.2/18.3/18.5/18.7. Verify wrapper SHA-256, use exact CI tool versions, pin reviewed base/service digests and record build inputs. |
| CI-06 | Medium | TLS and migrations run in Compose, while the current smoke creates a fresh application workload only. It does not model upgrade from a prior schema or verify BFF traffic and final reconciliation. | 18.4/18.6. Add clean/upgrade migration checks with synthetic versioned fixture data and a focused BFF smoke with reconciliation. |
| CI-07 | Medium | Frontend verification is sensitive to exact runtime support and ignored env overrides. Earlier verification established the Node minimum and production rejection, but no automated artifact job protects it. | 18.3. Clean checkout, supported pinned LTS, frozen install and process-level positive/negative release checks. |
| CI-08 | Low | Testing and frontend docs lag the actual opt-ins and opaque-session architecture. | 18.8. Update commands, role/Redis conditions and the session description. |

No critical application regression was demonstrated by this audit. CI-01 through CI-03 are release-gate design blockers until the required checks can demonstrate they fail closed. They do not block writing the first backend workflow after approval.

## Proposed CI architecture

```mermaid
flowchart TD
  Trigger["Pull request, main push or manual run"]
  Trigger --> Backend["Backend regression · Java 21 / Maven"]
  Trigger --> Frontend["Frontend regression · Bun / Node LTS"]
  Trigger --> Images["Build backend, gateway and migrator images"]
  PG["Disposable PostgreSQL 15"] --> Backend
  Redis["Disposable Redis 7.4"] --> Backend
  Backend --> Gate["FinWallet CI / Required verification"]
  Frontend --> Smoke["Isolated Compose smoke + Node BFF"]
  Images --> Smoke
  Images --> Gate
  Smoke --> Gate
  Frontend --> Gate
  Trigger --> Security["Repository and dependency checks"]
  Security --> Gate
```

Use one workflow with named jobs and one stable required aggregation check, initially aggregating only the jobs introduced at each approved phase. A single workflow keeps cross-boundary failures visible and makes dependencies explicit. Separate workflows are useful later for independently scheduled scans or long-running experiments. Reusable workflows offer little value with one repository and no second consumer.

Use Linux hosted runners and GitHub service containers for the Maven job. Published dynamic ports let the host JVM use loopback addresses, matching Redis and gateway fixtures. Use Compose for image and topology verification since it already expresses migration ownership, TLS, startup and service-name networking. Testcontainers would require rewriting the existing fixture lifecycle and adds no immediate coverage. Keep image build and Compose smoke in one runner job with ordered steps at first, or explicitly transfer/rebuild the images if split. GitHub runners do not share a Docker daemon across jobs.

Start with `pull_request`, protected default-branch `push`, and manual dispatch. Add `merge_group` if a merge queue is configured. Avoid path filters for required jobs. An aggregation job should always evaluate dependencies and fail for any required job result other than success, including a skip or cancellation. Key concurrency by workflow plus PR number or ref, with superseded-PR cancellation only. Keep independent default-branch/manual runs from cancelling the latest PR check. Require the current commit's GitHub Actions status in branch rules after successful fork and failure drills. [GitHub required status checks](https://docs.github.com/en/pull-requests/how-tos/merge-and-close-pull-requests/troubleshooting-required-status-checks)

Default to `contents: read`, no repository secrets or deployment permissions, no persisted checkout credentials, immutable action SHA pins, and no `pull_request_target` execution of contributor code. Use the runner's ephemeral service credentials only. Cache dependency downloads keyed by OS, architecture and version/lock inputs. Never cache test results, environments, databases or output artifacts as proof of a passing run. Keep sanitized summaries and results for a proposed 14 days. Use a bounded job timeout, explicit readiness checks, keep failure logs before teardown and propagate nonzero exits. Avoid making a retry erase the original failure.

For frontend CI use a reviewed exact Node LTS patch supporting JSON source tokens and an exact Bun version, starting with the observed Bun 1.4.4. Use Node to run the compiled Nitro server. Build in a clean checkout and supply `FINWALLET_API_BASE_URL` only at server runtime. Test expected success and failure for mock flags, absent upstream and insecure upstream, using an isolated local HTTPS fixture. Cover number/string monetary DTOs across the RPC serialization boundary. Production deployment, registries, Kubernetes, Terraform, cloud, real providers, production credentials and production migrations stay outside Feature 18.

## Financial invariant coverage matrix

Backend class paths are rooted at [backend tests](../src/test/java/finwallet_api/). Frontend case paths are rooted at [frontend source](../../finwallet-frontend/src/).

| Invariant | Existing evidence | Remaining gate or coverage |
| --- | --- | --- |
| Transfer atomicity and balanced ledger | `TransferIntegrationTest#completedTransferCreatesCorrectLedgerPairAndReconcilesBalances`; `TransferReversalIntegrationTest#rollsBackTransferRecordBothBalancesAndFirstLedgerEntryOnDatabaseFailure` | Release-blocking if absent, skipped or failed. |
| Concurrent overspending, lock order and idempotency | `TransferConcurrencyTest` exercises overspending, same-key replay/conflict and opposite directions; `TransferPolicyIntegrationTest` exercises limits and concurrent policy decisions | Release-blocking. Run against PostgreSQL, without cross-suite sharing. |
| Provider validation and duplicate events | `ProviderConfirmationIntegrationTest`; `ExternalGatewayIntegrationTest#concurrentSignedRedeliveryPostsOnlyOneJournalPair` and signed-body tests | Release-blocking. Add CI real-topology exercise for trusted TLS. |
| Withdrawal reserve/release and dispatch | `WithdrawalLifecycleIntegrationTest` checks safe expiry, cancel/settlement races, retained unknown holds and late settlement; gateway timeout and definitive failure cases | Release-blocking. A process-restart recovery smoke is a non-blocking extension. |
| Refunds | `ExternalGatewayIntegrationTest` covers full/partial, concurrent caps, refund vs transfer, late/conflicting evidence, payout returns and rollback | Release-blocking. Keep partial refund in the smoke. |
| Reversal and wallet freezing | `TransferReversalIntegrationTest` and `WalletAdministrationIntegrationTest#freezeAndFinancialWritesHonorTheSameRowLock` plus frozen withdrawal lifecycle | Release-blocking. |
| Reconciliation consistency and overflow | `LedgerReconciliationIntegrationTest` checks corrupted balances, snapshot consistency and aggregates outside long range; `TransferReversalIntegrationTest` checks overflow; transfer and gateway suites exercise monetary boundaries | Release-blocking regression suite. High-priority live reconciliation after synthetic Compose activity. |
| Authorization and isolation | `SecurityIntegrationTest`, `WalletControllerIntegrationTest`, `TransferHistoryIntegrationTest`, `RuntimePrivilegesIntegrationTest`; frontend `auth-session.test.ts` and `financial-queries.test.tsx` | Release-blocking. High-priority BFF-to-Compose check with synthetic accounts. |
| Monetary wire precision | Backend `TransferControllerValidationTest`, integration suites; frontend `money.test.ts`, `wallet.server.test.ts`, `wallet-activity.server.test.ts` and `transfer.server.test.ts` | High-priority: persist a small compiled Node/BFF exercise across RPC serialization. Keep isolated extreme-value fixtures. |

## Implementation roadmap

Feature 18.2 implements the backend job and aggregate check. See the [backend verification record](feature-18-2-backend-ci-verification.md) for current evidence and the hosted-run prerequisite. Feature 18.3 adds the independent frontend job and requires both results in the aggregate. See the [frontend verification record](feature-18-3-frontend-ci-verification.md). Feature 18.4 adds the [integration infrastructure checks and local launcher](feature-18-4-integration-infrastructure-verification.md). Feature 18.5 adds the [mandatory Docker build and image checks](feature-18-5-docker-build-verification.md). Feature 18.6 adds [isolated deployment and browser smoke checks](feature-18-6-deployment-smoke-verification.md). Feature 18.7 adds the [security evidence gate and CI reliability assessment](feature-18-7-security-and-ci-verification.md). Outstanding service image advisories block the aggregate. Hosted execution, the required-check failure drill and branch protection remain pending.

Feature 18.7A clears the frontend security findings. Service image advisories still block progression. [Remediation report](feature-18-7a-vulnerability-remediation.md)

Feature 18.7B documents the remaining service image risks and records individual draft dispositions outside the active gate. The release remains blocked. [Infrastructure risk assessment](feature-18-7b-infrastructure-risk-assessment.md)

Feature 18.7C separates authorization to collect native hosted CI evidence from production release approval. A draft PR can run all five jobs while the image policy is expected to fail. The application remains blocked and the active exception list is empty. Remote operations for 18.8A require separate approval at the pre-push checkpoint. [Targeted remediation and hosted procedure](feature-18-7c-final-remediation-assessment.md) · [Hosted verification checkpoint](feature-18-8a-hosted-ci-verification.md)

Feature 18.8A completed initial, failure-drill and recovery runs on native AMD64. Feature 18.8B completed engineering review and handover. Required verification remained red because of the image policy. Integration review, branch protection and release remain separate decisions. [Hosted evidence](feature-18-8a-hosted-ci-verification.md) · [Final handover](feature-18-8b-final-ci-cd-review.md)

Proposed paths are illustrative. Phase 18.2 includes minimal disposable Postgres/Redis and grants from its first real full-suite check. Phase 18.4 consolidates and expands that setup. A temporary unit-only check may help development, but cannot become the required backend gate.

| Phase and objective | Expected files and dependencies | Tasks, acceptance and verification | Risk and rollback |
| --- | --- | --- | --- |
| **18.2 Backend CI** | `.github/workflows/ci.yml`, test-report helper and minimal fixture bootstrap under `finwallet-api/scripts/ci/`. Java 21, wrapper, PG and Redis. | Establish stable backend job, wrapper checksum, `./mvnw -B -ntp test`, named-suite XML verification and failure summaries. Missing infra, test failure or missing XML must fail. | Keep existing local invocation. Revert workflow wiring independently and leave financial tests intact. |
| **18.3 Frontend CI** | Same workflow, frontend CI runtime check and version declarations as needed. Bun lockfile and Node LTS. | Frozen install, lint with zero warnings, Vitest, tsc, Node build, artifact start, release rejection and monetary contract checks. `bun run lint --max-warnings=0`, `bun run test`, `bun x --no-install tsc --noEmit`, `NITRO_PRESET=node-server bun run build`. | Runtime regression or false positive from env leakage. Restore prior known-good tool pins and retain isolated checks. |
| **18.4 Database, Redis and integration infrastructure** | Shared CI bootstrap scripts, testing guide, migration fixtures if needed. Depends on 18.2. | Factor service readiness and grant setup. Validate clean and previous-version upgrades for both histories, run Flyway again and verify restricted access. Run full Maven and targeted `RuntimePrivilegesIntegrationTest,AuthRateLimitIntegrationTest,PasswordRecoveryIntegrationTest,ExternalGatewayIntegrationTest` with opt-ins. | Privilege drift or DDL on the wrong target. Require named disposable resources, retain last known-good isolated setup. |
| **18.5 Docker builds** | Workflow image job, optional reviewed digest pins in `Dockerfile` and Compose. Depends on Java gate design. | `docker compose --env-file <generated> config --quiet`, then `docker compose --env-file <generated> build backend gateway backend-migrate gateway-migrate`. Verify non-root app targets and no secret build inputs. Frontend remains a Node artifact. | Cold build time and registry failure. Revert image inputs to known-good pins, keep failures visible. |
| **18.6 Compose and E2E** | Workflow steps and small smoke additions under `scripts/`, optional BFF fixture in frontend. Depends on 18.3–18.5. | Unique Compose project, generated secrets, `docker compose up -d --wait`, public cert export and existing Python smoke. Start the built BFF, validate auth/wallet/activity and release policy over trusted TLS, assert reconciliation and collect safe logs. Always tear down only the ephemeral project. | Race or cleanup failure. Keep current API smoke as independent evidence, preserve local volumes and rollback new harness changes separately. |
| **18.7 Security, gating and optimization** | Pinned Trivy, scan policy, diagnostics and CI wiring. Depends on verified jobs. Branch rules require separate approval. | Scan resolved dependencies, deployment images and checkout secrets. Reject stale or incomplete evidence and report blocked advisories. Rehearse the required-check status locally. Run fork, cancellation and required-check drills in 18.8 after authorization. | Required-check deadlock or bypass. Change rules only after replacement check succeeds. Keep a documented admin recovery route. |
| **18.8A Hosted evidence** | Temporary branch or draft PR with an approved revision. Requires explicit authorization to push and run. | Collect native AMD64 results, a baseline, a controlled mandatory-job failure and recovery. Preserve the security policy and expect an aggregate failure while the image blocker remains. | No merge, deployment or remote settings changes. Keep failure evidence and close the draft after collection. |
| **18.8 Final release verification** | Final verification report and operational documentation. Requires the existing security policy to pass. | Review fresh mandatory results, scanner evidence, failure logs and safe teardown. Treat branch protection and release decisions as separate approvals. | Hosted evidence alone cannot authorize a release. |

## Original planning verdict

**READY TO PROCEED TO FEATURE 18.2** after explicit approval. The repository already supplies the needed test runner, schema migrations and runtime-role grant scripts. Establish a non-skipping backend baseline before treating any new status check as a release gate. No CI workflow or application code was modified during this phase.

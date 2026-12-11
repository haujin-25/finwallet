# Feature 19.2 logging and correlation verification

This phase adds a bounded JSON operational stream to the Java API and simulator, extends the existing BFF stream and retains sanitized Docker build failure classifications. Financial audit storage, accounting, authentication, provider verification, retries, deadlines and the security policy retain their existing contracts.

## Operational records

| Field | Contract |
| --- | --- |
| `timestamp`, `level`, `service` | UTC ISO-8601, INFO or WARN, and a fixed FinWallet process name. |
| `event`, `operation`, `outcome` | Closed categories. Request and protocol status classes distinguish completion, rejection and failure. Business rejection and idempotency conflict are INFO. |
| `requestId`, `correlationId`, `downstreamRequestId` | Optional server-generated UUIDs or validated peer identifiers from the paths below. No financial references or idempotency keys. |
| `durationMs`, `status`, `errorCategory` | Integer monotonic elapsed milliseconds, HTTP status when available, and bounded error category for applicable failures. BFF error records retain their existing `code`. |
| `environment` | Optional Java deployment annotation. Set `FINWALLET_LOG_ENVIRONMENT` to `local`, `ci` or `production`. Other values are omitted. |

Operational events are compact JSON lines in local and deployed environments. Framework and lifecycle logs keep their existing format. Spring Boot's native structured output is suitable for general framework logs, but formats free-text framework messages and can include arbitrary MDC fields and stack traces by default. The simulator starts a JDK server without a Boot logging lifecycle. The small Java serializer uses the existing Jackson and SLF4J MDC dependencies and emits only explicit fields to stdout across both launchers. Node retains the guarded diagnostic sink. Existing audit logs and stored financial records have separate access and retention requirements. [Spring Boot structured logging](https://docs.spring.io/spring-boot/4.1/reference/features/logging.html)

| Scope | Events and meaning |
| --- | --- |
| HTTP | Backend and simulator request completion, backend escaped request failure, BFF request completion/errors and upstream response/transport evidence. Events omit raw paths, route arguments and query text. Healthy backend readiness polling is omitted. |
| Transfers | Commit, rollback and replay at transaction completion for registered posting branches. Expected rejection, conflict and unexpected operation failure at the controller boundary. The HTTP response still uses the existing idempotency contract. |
| Funding/refunds | Creation and replay recorded on transaction completion. Settlement confirmation processing reported after its transaction returns, including an explicit unresolved outcome for simulated uncertainty. A completed processing attempt may be a duplicate/no-op and is not evidence of a new ledger posting. Provider verification rejects incompatible evidence without logging it. |
| Gateway and scheduled work | The Spring client records HTTP and transport outcomes. Each dispatch candidate, withdrawal sweep item and simulator delivery establishes its own root. Dispatch completion is a processed attempt and does not by itself indicate that a provider accepted or settled it. |
| Reconciliation | Report completion/discrepancy after snapshot transaction completion. Unexpected calculation failure is separate. Evidence omits amounts and discrepancy details. |

```json
{"timestamp":"2026-12-07T08:00:00Z","level":"WARN","service":"finwallet-backend","event":"gateway_request","operation":"dispatch","outcome":"unavailable","errorCategory":"transport","correlationId":"8f40d94e-7534-4dbe-9bb7-919558380a93","durationMs":3000}
```

## Correlation and trust

```mermaid
sequenceDiagram
    participant Browser
    participant BFF
    participant API as Spring API
    participant GW as Gateway
    Browser->>BFF: Same-origin request
    BFF->>API: HTTPS request
    API-->>BFF: Spring-generated X-Request-ID
    BFF-->>Browser: BFF-generated X-Request-ID
    Note over BFF,API: BFF logs downstreamRequestId from the Spring response
    API->>GW: Authenticated simulator request with X-Correlation-ID
    GW-->>API: Gateway request ID and accepted correlation root
    GW->>API: Signed asynchronous callback starts a separate root
    API-->>GW: Spring-generated X-Request-ID
    Note over API,GW: Gateway logs callback downstreamRequestId
```

Values are exactly 36 lowercase ASCII characters in UUID form, using hex digits and hyphens. Public Spring requests ignore supplied request and correlation headers. Each Spring response keeps its generated `X-Request-ID` and adds `X-Correlation-ID` equal to its root. BFF generates its own request UUID and exposes it on successful and error responses. Its configured HTTPS upstream response ID is validated and logged as `downstreamRequestId`. The user bearer credential establishes user identity only. The same linking applies to upstream HTTP error responses. On a transport failure the sender's local ID remains available.

The internal simulator accepts exactly one well-formed `X-Correlation-ID` after the existing service bearer secret has authenticated the request. Missing, duplicate, malformed and unauthenticated headers establish a new root. Spring sends the header through the configured simulator adapter only. Callback signatures bind the body and do not authenticate arbitrary headers, so callbacks start a new Spring root and use the validated response ID to link back to the simulator delivery. This design does not persist diagnostic IDs across queued work or send headers to real providers. Future trace/span IDs have a different lifecycle and protocol. No ID changes authentication or authorization decisions.

Spring and the gateway open MDC scopes and restore prior values on completion and exceptions. Scopes are explicitly opened in scheduled work. Async threads do not inherit implicit logging context. The BFF uses its existing AsyncLocalStorage and suppresses work attributed to a closed context. Financial event hooks use the owning transaction's completion result and register only bounded typed facts. Logger failure is best effort and cannot change the outcome delivered to the caller. There are no new exporter calls, retries or writes within posting transactions.

To investigate a failed funding request, use the BFF response request ID to locate its `upstream_completed` record, then search the Spring log by `downstreamRequestId`. For an in-request gateway evidence call the Spring/gateway records share the Spring correlation ID. A provider dispatch performed later has a separate scheduled root. Start with the gateway dispatch and callback time window, then follow the callback's downstream ID into Spring. For a financial determination, use authorized audit and ledger views rather than joining on or exposing payment identifiers in stdout.

## Docker build evidence

The image wrapper reads combined BuildKit output in fixed chunks, carries at most a small partial line and retains the last 80 recognized classifications on each failed build. It records stage, original process exit code or timeout category, a truncation marker when the line or event budget is exceeded, and explicit omission of unclassified output. Retained strings are fixed categories for dependency transfer and resolution, compilation, Dockerfile parsing, BuildKit resolution/cache/solver and resource or network symptoms. No output fragment, URL, command argument or credential is included. Sanitized lines go to the existing summary and its 14-day artifact. The image job remains failed on an unsuccessful build and cannot progress to an image scan. A successful build still requires complete scan evidence and a passing policy. Run `python3 -B -m unittest discover -s finwallet-api/scripts/ci -p container_images_test.py` from the repository root.

The gap observed during hosted run 47748766529 attempt 1 is covered by failure fixtures. The original Docker failure's cause remains unknown. The gateway request timeout, Compose startup deadline, HTTP read deadline and local PostgreSQL bootstrap connectivity issue remain separate open findings. Per-hop elapsed records can help with request timing, and the Docker summary can help distinguish build phases. This change does not alter deadlines or retry failed operations.

## CI and release

Backend mandatory XML evidence includes the scoped logging, transaction completion and authenticated simulator correlation tests. Frontend mandatory Vitest evidence includes the validated response-link case. The Docker job requires the diagnostic fixtures. The deployment evidence checks for valid BFF, simulator and callback joins without writing full container logs or request IDs to the uploaded summary. Existing mandatory report and aggregate enforcement are retained.

Application release remains blocked. The latest confirmed Feature 18 scan recorded 134 infrastructure blockers, with no active exceptions. That is inherited evidence. No new advisory assessment or GitHub-hosted run is claimed for this phase.

## Local verification

Commands below were run locally against the Feature 19 sources on macOS ARM64. The frontend script ran from a clean disposable source copy, and the backend script created fresh Docker PostgreSQL and Redis instances. The maintained scripts used the application toolchain on PATH. The local Node runtime was 22.23.5, Bun was 1.4.4 and Java was Temurin 21.

```bash
CI_MAVEN_REPOSITORY=/tmp/finwallet-audit-maven CI_DIAGNOSTICS_DIR=/tmp/fw192-backend \
  bash finwallet-api/scripts/ci/local-backend.sh
# From the disposable frontend source copy
CI_DIAGNOSTICS_DIR=/tmp/fw192-frontend bash scripts/ci/frontend.sh
bun x --no-install vitest run src/lib/request-diagnostics.server.test.ts
# From the repository root
python3 -B -m unittest discover -s finwallet-api/scripts/ci -p '*_test.py'
python3 -B -m unittest discover -s finwallet-api/scripts/ci -p test_verify_reports.py
actionlint
git diff --check
```

- Maven and mandatory report verification passed with **354 tests**, zero failures, errors or skips and 26 mandatory suites. The simulator integration suite passed 20 tests and the operational log suite passed three. Flyway bootstrap, restricted role grants and isolated PostgreSQL/Redis connectivity passed.
- The focused BFF diagnostics file passed eight tests. Full frontend verification passed **156 tests across 16 files**, zero failures, skips or todos, and 145 mandatory cases across 14 files. The frozen Bun install, lint, TypeScript, release and canary builds, Node runtime and production policy rejection checks passed.
- The three Docker diagnostic fixtures passed as part of the 13 security/container fixtures. The 13 backend report verifier fixtures, actionlint, shell syntax checks, Python syntax checks and whitespace checks passed.

### Native ARM64 deployment verification

```bash
PLAYWRIGHT_BROWSERS_PATH=/tmp/fw186-browser-current/browsers \
  CI_DIAGNOSTICS_DIR=/tmp/fw192-smoke CI_KEEP_LOCAL_LOGS=1 \
  python3 -B finwallet-api/scripts/ci/deployment_smoke.py --platform linux/arm64 \
  --artifact "$(cat /tmp/fw192-front-path)/.output/server/index.mjs"
```

The locked browser dependency was installed with `bun install --frozen-lockfile` in `finwallet-api/scripts/ci/browser`. The smoke built fresh application images and initialized an owned project. The first run passed service readiness, both migrators, both restricted identities, SQLSTATE 42501 privilege denials, verified simulator TLS and invalid-credential rejection. The startup and infrastructure stage took 209.6 seconds. The following registration request exceeded the existing eight-second client read deadline. The backend recorded a 201 after 13,577 ms. That explains where the run stopped and leaves the cause of the latency open. The first run never reached financial posting, browser or reconciliation stages.

Separately, sanitized backend integration logs contained 47 joined authenticated simulator request roots and 42 callback response-ID links. These are regression transport observations and the disposable deployment smoke provides separate topology evidence.

The independent run used the same command, with `CI_DIAGNOSTICS_DIR=/tmp/fw192-smoke-independent`. It rebuilt successfully and stopped at Compose startup when the backend became unhealthy. Both databases, Redis and the gateway were healthy. The TLS initializer and both migrators exited zero. Sanitized Spring startup evidence showed Tomcat initialization without a startup-completion marker. It did not identify the reason for the delay. The disposable stack was cleaned up. No third attempt was made and neither timeouts nor retries were changed.

The correlation-summary parser passed a local synthetic positive case and rejected missing correlation evidence. Neither deployment run reached browser execution, restart persistence or reconciliation, so there is no fresh result for those checks. The previous Feature 18 reconciliation and browser passes remain historical evidence. All five reliability findings remain open, including the two that recurred during these attempts.

**Readiness verdict** — **READY WITH PREREQUISITES**. Complete one representative clean deployment run with trusted HTTPS, real browser scenarios, required correlation evidence, restart persistence and zero reconciliation discrepancies before treating the deployment acceptance checks as complete. No hosted execution or application release approval was obtained.

## Change inventory

The following paths accompany this report in the Feature 19 worktree.

- [.github/workflows/ci.yml](../../.github/workflows/ci.yml)
- [CHANGELOG.md](../../CHANGELOG.md)
- [finwallet-api/README.md](../README.md)
- [finwallet-api/scripts/ci/container_images.py](../scripts/ci/container_images.py)
- [finwallet-api/scripts/ci/deployment_smoke.py](../scripts/ci/deployment_smoke.py)
- [finwallet-api/scripts/ci/required-tests.json](../scripts/ci/required-tests.json)
- [finwallet-api/src/main/java/finwallet_api/audit/service/AuditCorrelationFilter.java](../src/main/java/finwallet_api/audit/service/AuditCorrelationFilter.java)
- [finwallet-api/src/main/java/finwallet_api/funding/gateway/GatewayDispatch.java](../src/main/java/finwallet_api/funding/gateway/GatewayDispatch.java)
- [finwallet-api/src/main/java/finwallet_api/funding/gateway/GatewayHttpAdapter.java](../src/main/java/finwallet_api/funding/gateway/GatewayHttpAdapter.java)
- [finwallet-api/src/main/java/finwallet_api/funding/service/FundingService.java](../src/main/java/finwallet_api/funding/service/FundingService.java)
- [finwallet-api/src/main/java/finwallet_api/funding/service/FundingSettlementService.java](../src/main/java/finwallet_api/funding/service/FundingSettlementService.java)
- [finwallet-api/src/main/java/finwallet_api/funding/service/RefundService.java](../src/main/java/finwallet_api/funding/service/RefundService.java)
- [finwallet-api/src/main/java/finwallet_api/funding/service/WithdrawalSweep.java](../src/main/java/finwallet_api/funding/service/WithdrawalSweep.java)
- [finwallet-api/src/main/java/finwallet_api/reconciliation/service/LedgerReconciliationService.java](../src/main/java/finwallet_api/reconciliation/service/LedgerReconciliationService.java)
- [finwallet-api/src/main/java/finwallet_api/transfer/controller/TransferController.java](../src/main/java/finwallet_api/transfer/controller/TransferController.java)
- [finwallet-api/src/main/java/finwallet_api/transfer/service/TransferService.java](../src/main/java/finwallet_api/transfer/service/TransferService.java)
- [finwallet-api/src/main/java/finwallet_gateway/GatewayServer.java](../src/main/java/finwallet_gateway/GatewayServer.java)
- [finwallet-api/src/test/java/finwallet_api/funding/gateway/ExternalGatewayIntegrationTest.java](../src/test/java/finwallet_api/funding/gateway/ExternalGatewayIntegrationTest.java)
- [finwallet-frontend/README.md](../../finwallet-frontend/README.md)
- [finwallet-frontend/scripts/ci/required-tests.json](../../finwallet-frontend/scripts/ci/required-tests.json)
- [finwallet-frontend/src/lib/diagnostics.test.ts](../../finwallet-frontend/src/lib/diagnostics.test.ts)
- [finwallet-frontend/src/lib/diagnostics.ts](../../finwallet-frontend/src/lib/diagnostics.ts)
- [finwallet-frontend/src/lib/request-diagnostics.server.test.ts](../../finwallet-frontend/src/lib/request-diagnostics.server.test.ts)
- [finwallet-frontend/src/lib/request-diagnostics.server.ts](../../finwallet-frontend/src/lib/request-diagnostics.server.ts)
- [finwallet-frontend/src/services/api/spring-client.server.ts](../../finwallet-frontend/src/services/api/spring-client.server.ts)
- [finwallet-api/docs/feature-19-observability-plan.md](feature-19-observability-plan.md)
- [finwallet-api/scripts/ci/container_images_test.py](../scripts/ci/container_images_test.py)
- [finwallet-api/src/main/java/finwallet_api/common/observability/OperationalLog.java](../src/main/java/finwallet_api/common/observability/OperationalLog.java)
- [finwallet-api/src/test/java/finwallet_api/common/observability/OperationalLogTest.java](../src/test/java/finwallet_api/common/observability/OperationalLogTest.java)

## Bounded deployment follow-up

### Registration read deadline

On the first isolated stack the backend started at 08:24:39 UTC after both migrators completed. TLS, service readiness, invalid gateway authentication rejection and restricted database role checks passed. The registration client expired on its existing eight-second read deadline while waiting for the HTTPS response status. The backend completion record for the registration has request UUID suffix `bdc25531`, duration 13,577 ms and HTTP 201 at 08:25:36.064 UTC. Subtracting the monotonic duration gives an approximate filter entry at 08:25:22.487 UTC. This measures the server filter interval, with no independent client send timestamp or browser/BFF hop for this request. The smoke helper called Spring directly.

The 201 is strong evidence that registration committed. The controller constructs the success body by calling the transactional UserService through its Spring proxy. The service checks email uniqueness, runs BCrypt, flushes the user and creates the wallet in the same transaction. Successful proxy return precedes serialization of the 201. The client did not receive the success, and there was no independent database read-back before disposable cleanup. The prior response therefore cannot serve as a client acknowledgement, though it indicates the standard success path passed the commit boundary. No account state was replayed.

The request total does not isolate password hashing, rate limiting, pooled connection acquisition, SQL statements, commit, serialization, scheduling or warm-up. No per-operation CPU, memory, lock-wait or GC evidence was collected. This registration path has no new financial transaction-completion hook. The new request-scoped MDC setup and UUID/header work are local. The completion timer stops before JSON serialization and the completion line's synchronous stdout write, so the recorded 13.6 seconds cannot be attributed to that write. End-to-end logging overhead was not separately measured.

### Spring startup

The second project built successfully. Both databases, Redis and the gateway were healthy and the TLS job and both migrators exited zero. Backend logs at UTC 08:27:27 show Spring startup, at 08:27:56 Tomcat initialization, at 08:27:59 Hikari pool startup completion and at 08:28:12 JPA entity manager factory initialization. No Tomcat-started or Spring-started marker followed in the retained logs. Compose observed an unhealthy backend and the owned project was torn down. No evidence establishes the outer 180-second wait as the specific failure condition rather than Compose returning on the unhealthy status. An application readiness response, full exception, sampled container resources and probe history were unavailable.

Feature 18 recorded the same broad pattern with dependencies and migrators ready while Spring had not finished. The available evidence does not connect the incidents to a single mechanism. Feature 19.2 adds no Spring starter, appender configuration, exporter, network dependency or readiness dependency. The new JSON mapper initializes when operational logging code is first used and the logs do not isolate class loading costs. There is no confirmed logging initialization failure or startup regression. The first run completed Spring startup using the same sources. All five reliability findings remain open.

### Implementation review

- Public Spring and BFF requests use server-generated roots. The simulator accepts a single well-formed root only after bearer authentication on its configured service interface. BFF request linkage relies on a validated Spring response UUID, including for HTTP error responses. A transport timeout has only the local request ID because response headers never arrived. Signed callbacks start independent Spring context and the gateway links the response ID. This is per-hop linkage with one authenticated propagation path, without end-to-end trace propagation.
- UUID format validation precedes use in operational fields. Servlet and gateway MDC scopes restore prior context in try-with-resources. The BFF closes its AsyncLocalStorage context and discards diagnostic work arriving after completion. Tests cover nested and detached context, interleaved BFF failures, forged headers and authenticated simulator propagation. Existing backend integration evidence yielded 47 authenticated cross-service root matches and 42 callback response links without exposing IDs in the report.
- Transfer, funding and refund committed records are selected through transaction synchronization only on the appropriate new-operation branch. Replay registers a separate result. Rollback selects the rollback result. Settlement processing records the returned transaction outcome and does not assert a distinct posting when handling a duplicate. The logger catches runtime serialization/sink failures and reports only typed facts. Tests exercise callback ordering and status handling with simulated transaction completion, the throwing sink, and full integration coverage of actual ledger rollback, replay and audit behavior. The test that invokes transaction callbacks directly does not amount to tracing the logging callback through an induced database commit failure.
- The Docker wrapper stores a bounded 4 KiB read chunk, a partial line limited to 2 KiB and the last 80 fixed classifications. Its fixtures preserve child exit 17 in the summary, reject incomplete scan evidence, exclude synthetic credential text and show truncation with large input. The categories distinguish common Maven dependency and compilation problems, Dockerfile parse errors, BuildKit cache/metadata/solver errors, disk exhaustion and connection resets or timeouts. Failed Dockerfile instructions may appear only as solver failure, and other resource/network errors can fall into the generic category. Raw file/line detail, repository URLs, arguments, instructions and exception text are intentionally absent.
- A focused subprocess probe confirmed a non-blocking retention defect. A recognizable final line without a newline is discarded on EOF, while status 17 and fail-closed behavior are preserved. If approved separately, route the bounded pending buffer through the same classifier at EOF and add a fixture for an unterminated line containing both a known marker and a credential canary. Keep the same output caps, timeouts and failure status. No implementation change was made in this follow-up.

### Hosted verification proposal

Read-only GitHub checks confirmed that remote main remains `3d0ce638f3eb3947c6b9634dcb5f027491286e34`, the Feature 18 verification branch remains `519a3ba25da12d8603089e04b816dfce71fcec14`, draft PR #1 is open, and the Feature 19 branch name is unused remotely. Local Feature 19 is still at that Feature 18 milestone. Its main merge base is the current main revision.

The existing PR trigger only includes PRs targeting main, so a stacked PR against the Feature 18 verification branch would not run it. A feature-branch push is also excluded. Manual dispatch is declared in the candidate, but GitHub requires the workflow to exist on the default branch and main contains no workflow directory at the checked revision. The smallest safe option is **one new draft PR targeting main**, titled **Verify Feature 19.2 logging and correlation on GitHub-hosted Linux AMD64**. Its PR comparison will include Feature 18 because that milestone remains unmerged. The proposed commit contains Feature 19 documentation and implementation only. A draft PR authorizes verification without integration or release. No trigger change, temporary base push or extra dispatch is needed. [GitHub workflow events](https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows)

The candidate is the report itself and all 29 paths linked in the change inventory. The review found zero staged paths and zero generated/configuration exclusions or common secret-signature matches in those 30 files. This was a targeted path and signature check. The hosted dependency and secret job still supplies mandatory current-tree scanner evidence. Before writing a commit, compare the staged inventory to the 30-path reviewed list, inspect the staged diff for sensitive and unrelated changes, and run staged whitespace validation. Use the approved feature branch only. Do not merge either PR. Exact operations are listed below.

Expected outcomes are pass for Backend regression, Frontend regression, Dependency and secret verification and Deployment topology verification. Docker build verification should complete builds, metadata inspection and all image scans. Expect that job and Required verification to reject the actual findings if current infrastructure policy violations remain. An absent report, incomplete coverage, build failure, scanner failure or deployment failure is unexpected and separate. Record the merge-checkout SHA and PR head SHA, as well as the run ID, runner, job status, elapsed time, mandatory case evidence, scan database timestamp and current severity counts. Review only the approved sanitized artifacts for disclosure. Feature 18 observed 2m53s–3m04s elapsed and 7m33s–7m59s summed job time on native Linux AMD64. Use about three minutes wall time and eight runner-minutes as a planning baseline, with no guaranteed runtime or cost.

Hosted acceptance still requires mandatory backend/frontend reports, dependency and secret reports, all image builds and scan targets, trusted HTTPS, restricted credentials, registration/login, transfer and funding, all correlation joins, the three browser scenarios, restart persistence, zero reconciliation discrepancies, sanitized artifacts and fail-closed aggregate status. Deployment acceptance is incomplete. Feature 19.3 remains on hold.

### Proposed Git operations, subject to explicit approval

Run the following from `/Users/jin/Developer/finwallet-feature-19` on `feature/19-observability`. Verify the base SHA and ensure the index is empty before staging.

```bash
git add -- \
  .github/workflows/ci.yml \
  CHANGELOG.md \
  finwallet-api/README.md \
  finwallet-api/scripts/ci/container_images.py \
  finwallet-api/scripts/ci/deployment_smoke.py \
  finwallet-api/scripts/ci/required-tests.json \
  finwallet-api/src/main/java/finwallet_api/audit/service/AuditCorrelationFilter.java \
  finwallet-api/src/main/java/finwallet_api/funding/gateway/GatewayDispatch.java \
  finwallet-api/src/main/java/finwallet_api/funding/gateway/GatewayHttpAdapter.java \
  finwallet-api/src/main/java/finwallet_api/funding/service/FundingService.java \
  finwallet-api/src/main/java/finwallet_api/funding/service/FundingSettlementService.java \
  finwallet-api/src/main/java/finwallet_api/funding/service/RefundService.java \
  finwallet-api/src/main/java/finwallet_api/funding/service/WithdrawalSweep.java \
  finwallet-api/src/main/java/finwallet_api/reconciliation/service/LedgerReconciliationService.java \
  finwallet-api/src/main/java/finwallet_api/transfer/controller/TransferController.java \
  finwallet-api/src/main/java/finwallet_api/transfer/service/TransferService.java \
  finwallet-api/src/main/java/finwallet_gateway/GatewayServer.java \
  finwallet-api/src/test/java/finwallet_api/funding/gateway/ExternalGatewayIntegrationTest.java \
  finwallet-frontend/README.md \
  finwallet-frontend/scripts/ci/required-tests.json \
  finwallet-frontend/src/lib/diagnostics.test.ts \
  finwallet-frontend/src/lib/diagnostics.ts \
  finwallet-frontend/src/lib/request-diagnostics.server.test.ts \
  finwallet-frontend/src/lib/request-diagnostics.server.ts \
  finwallet-frontend/src/services/api/spring-client.server.ts \
  finwallet-api/docs/feature-19-2-logging-and-correlation-verification.md \
  finwallet-api/docs/feature-19-observability-plan.md \
  finwallet-api/scripts/ci/container_images_test.py \
  finwallet-api/src/main/java/finwallet_api/common/observability/OperationalLog.java \
  finwallet-api/src/test/java/finwallet_api/common/observability/OperationalLogTest.java
git diff --cached --name-status
git diff --cached --check
# Review the exact 30 paths and staged content before proceeding.
git commit -m 'feat: add structured logging and request correlation'
git push -u https://github.com/haujin-25/finwallet.git feature/19-observability
gh pr create --repo haujin-25/finwallet --draft --base main \
  --head feature/19-observability \
  --title 'Verify Feature 19.2 logging and correlation on GitHub-hosted Linux AMD64' \
  --body 'Verification only. Feature 18 is the unmerged base. No merge or release requested. Retain the existing image security policy.'
```

### Authorized EOF correction

The Docker wrapper now classifies a final bounded buffer at EOF using the same fixed allowlist as newline-terminated output. Empty and oversized buffers stay excluded. The added fixture checks terminated and unterminated output, exactly one classification, no synthetic credential disclosure and child exit 17. All four Docker diagnostic fixtures passed. The three existing candidate paths affected by this follow-up are this report, the wrapper and its fixture. The candidate remains 30 paths.

## Authorized hosted verification result

The EOF correction and the reviewed 30 paths were committed as `cb2a8f89edaf40195f18f43dfeb3f1a8b3a53a0f` on `feature/19-observability`. Local pinned Trivy checkout verification covered 490 files with zero secret findings. Four Docker diagnostic fixtures, Python syntax checks, actionlint and whitespace checks passed. The policy files were unchanged and the active exception list was empty. Full local application suites were not repeated for the Python-only correction.

[Draft PR #2](https://github.com/haujin-25/finwallet/pull/2) triggered [workflow run 47786149689, attempt 1](https://github.com/haujin-25/finwallet/actions/runs/47786149689) via `pull_request` on 2026-12-07 from 09:03:34 to 09:06:34 UTC. GitHub checked out test merge `ec157cef909ef7cab7b8626e1a5254f7fa1573dd`, with main and the approved Feature 19 head as parents. Its tree `9b43b664408cd227cf8e2cffac8a33b385d43074` exactly matched the approved commit tree. GitHub Actions used native Linux AMD64, Ubuntu 24.04.5 LTS runner image `20261129.29.1`. Main remains `3d0ce638f3eb3947c6b9634dcb5f027491286e34` and draft PR #1 remains open at `519a3ba25da12d8603089e04b816dfce71fcec14`.

| Job | Elapsed | Conclusion and evidence |
| --- | ---: | --- |
| Backend regression | 2m06s | Passed. 354 tests with zero failures, errors or skips. Mandatory evidence covered 26 suites, including request correlation, commit/rollback/replay logging and the existing financial/audit cases. PostgreSQL, Redis, Flyway and restricted runtime grants passed. |
| Frontend regression | 58s | Passed. 156 tests in 16 files with zero failures, skips or todos. All 145 mandatory cases in 14 files passed. Frozen install, zero-warning lint, TypeScript, BFF correlation checks, production build and Node runtime policy checks passed. |
| Dependency and secret verification | 33s | Passed. Complete Maven runtime/test, Bun frontend, browser-test and checkout evidence. Zero findings and zero checkout secrets across 490 files. |
| Docker build verification | 1m26s | Failed on completed image-policy evaluation. The four diagnostic fixtures, all three builds, AMD64 inspection and all five mandatory image scans completed. Backend, gateway and migrator used Java 21.0.13.1 and UID:GID 10001:10001. |
| Deployment topology verification | 2m49s | Failed at the cross-service correlation stage after the financial API and all three browser scenarios passed. |
| Required verification | 5s | Failed and recorded both `CONTAINER_RESULT: failure` and `DEPLOYMENT_RESULT: failure`. Backend, frontend and dependency security were all recorded as successful. |

All five artifacts were available with 14-day retention. A targeted Trivy scan of the downloaded artifact files found zero secrets. No raw service log or request ID was included in the retained deployment summary.

### Deployment and correlation

Both PostgreSQL instances, Redis, gateway and Spring were healthy. TLS initialization and both migrators exited zero. Startup and infrastructure checks took **29.5 seconds**. Trusted HTTPS passed, including simulator TLS in both directions. The expected SQLSTATE 42501 protected live DDL, ledger/payment deletion and audit/history writes. Backend financial operations used the deployed `finwallet_runtime` role.

Real registration, authentication, wallet creation, unauthorized rejection, 1,000-sen deposit, 250-sen partial refund, signed gateway evidence, duplicate replay protection, transfer idempotency, conflicting-key and insufficient-funds rejection and account isolation passed. The deposit/refund flow took 3.9 seconds, and the representative API stage including the runtime-role check took 2.2 seconds. These are aggregate stages. The artifact has no standalone registration duration. Gateway evidence showed one receipt and two balanced legs. The protected-session, transfer-history and logout-isolation browser scenarios all passed on Playwright 1.65.2 and Firefox 159.0. The 9.8-second browser stage verified 675/325 sen balances, two balanced transfer journals and one revoked backend refresh family.

The BFF-to-Spring response-ID intersection passed. The following Spring-to-simulator correlation-root intersection was empty, triggering `No authenticated backend-to-gateway correlation found.` This proves that the smoke verifier failed to find matching retained log records after the functional gateway flow succeeded. The retained evidence neither shows whether the header was absent/replaced nor whether the log reader omitted a valid record. The callback join runs after this assertion and was not reached. No distributed tracing was tested. The next bounded diagnostic would count parsed events and valid IDs per hop without retaining raw identifiers, then exercise the actual authenticated header over HTTPS to isolate propagation from ingestion. That work requires separate approval.

Cleanup removed the disposable Compose containers, networks and volumes. The failing assertion prevented migrator rerun, service restart and final reconciliation from executing. Balanced journals and passing browser checks are partial evidence. No fresh zero-discrepancy reconciliation or restart-persistence result was produced.

### Release policy and reliability

Trivy 0.76.2 used the vulnerability database updated at 2026-12-07 07:04:39 UTC and the image Java database updated at 01:00:23 UTC. All five image scan targets completed with structured evidence tied to the tested checkout. Application images had zero Critical or High records. PostgreSQL had four Critical and 123 High records, and Redis had seven High records. The aggregate **134 blocking records correspond to 67 unique advisory IDs**. CVE-2026-6653 remains a Critical blocker. CVE-2026-137075 is Medium in this report and remains escalated. An expected policy rejection was established from complete evidence, rather than inferred from the generic image job error.

The gateway request timeout, Compose startup deadline, HTTP read deadline, local PostgreSQL bootstrap connectivity issue and intermittent Docker build failure remain open. None recurred in this attempt, and the hosted path does not reproduce the local PostgreSQL client environment. Correlation evidence failure is a separate open issue. No workflow rerun, additional commit, push, merge or policy change was made. This hosted result is recorded locally only.

| Decision | Verdict |
| --- | --- |
| Feature 19.2 implementation | **INCOMPLETE**. The approved code is committed and regression-tested, but the required deployed correlation behavior is unverified. |
| Hosted verification | **COMPLETE**. All six job outcomes and their available artifacts were collected. |
| Deployment acceptance | **INCOMPLETE**. Two correlation joins, restart and reconciliation remain outstanding. |
| Application release | **NOT READY FOR RELEASE**. The security policy correctly rejected 134 findings. |
| Feature 19.3 | **NOT READY**. Resolve and verify the remaining Feature 19.2 deployment acceptance checks first. |

### Feature 19.2A follow-up

The hosted run did not preserve enough raw evidence to locate the exact lost record. The [targeted correlation correction report](feature-19-2a-correlation-correction.md) documents a reproducible fixed-tail evidence loss, real HTTPS dispatch and callback joins, and the operation-scoped verification correction awaiting a hosted run.

### Corrective hosted acceptance

[Run 47794658194](https://github.com/haujin-25/finwallet/actions/runs/47794658194), on commit `2fe1c04928575340ecfec36f71364067141e4d2a` in [draft PR #2](https://github.com/haujin-25/finwallet/pull/2), verified the operation-scoped collector on hosted Linux AMD64. It matched one authenticated Spring-to-simulator evidence lookup, one independent signed callback response link and 15 BFF response-ID links. The same deployment passed all three browser scenarios, migration rerun, restart persistence, zero-discrepancy reconciliation and cleanup. Backend passed 354 tests and 26 mandatory suites. Frontend passed 156 tests and 145 mandatory cases. All three images built and all five image scans completed. The existing policy rejected 134 infrastructure records, and Required verification correctly remained red. The [Feature 19.2A hosted result](feature-19-2a-correlation-correction.md#authorized-corrective-hosted-result) records the timings, evidence, open reliability findings and release restriction. This result completes Feature 19.2 without authorizing Feature 19.3 implementation or application release.

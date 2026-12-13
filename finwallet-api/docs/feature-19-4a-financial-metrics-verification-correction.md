# Feature 19.4A financial metrics deployment verification correction

The previous verifier accepted a synthetic scrape with positive cumulative transfer, deposit and refund totals, zero withdrawal gauges and a positive snapshot timestamp. That reproduction exercised the old production verifier and is recorded in the [Feature 19.4 report](feature-19-4-financial-metrics-verification.md#exact-candidate-inventory). The fixture now submits that aggregate as the evidence for all three transfer stages and requires rejection. The gap was in the deployment evidence. The previous 362-test backend regression and 156-test frontend evidence still apply to the unchanged application code.

The verifier uses authenticated loopback HTTPS scrape access. It compares separate baselines after checking persisted balances, response states and ledger postings. One isolated transfer posts exactly once. Its replay increments replay evidence while keeping the committed counter and ledger unchanged. Deposit, refund and withdrawal settlement require exact committed and provider verification deltas. Duplicate provider evidence must increment the receipt counter without a new deposit settlement. Settlement age requires a new timer observation and a finite non-negative sum delta matching the persisted creation-to-resolution interval. Financial comparisons check process start timestamps and permit missing baseline values only for lazily registered series.

A separate synthetic wallet isolates the withdrawal from browser and transfer balances. After migration rerun, the disposable gateway uses its supported delayed outcome fixture for the new withdrawal. The reservation and dispatch must commit, with no terminal counter increase on reservation. The verifier requires a fresh nonzero pending snapshot on both sides of restart and proves process-local reservation counter reset. It checks the persisted nonterminal state and balance reservation, then waits for the existing signed provider flow to complete and verifies the balanced withdrawal legs and released reservation. The controlled state is PROCESSING, so its unknown count and oldest unknown age are zero. The deterministic backend suite covers positive unknown age, stale snapshots, provider verification failures and failed reconciliation retention.

The existing observation budgets and application settings remain in force. A runner that completes the delayed withdrawal before a nonterminal state can be verified after restart provides insufficient reconstruction evidence and the deployment fails. There is no application retry, timeout adjustment or database state injection. A fresh authoritative zero-discrepancy reconciliation remains required alongside the new reconciliation meter evidence.

The CI fixture step is mandatory within deployment verification. The tests exercise the production comparison functions with complete evidence as well as missing stage observations, misleading positive totals, incorrect deltas, non-finite samples, unexpected process reset, missing provider or duration evidence, and missing, stale or incorrect post-restart snapshots. Failure summaries report approved metric dimensions and numeric observations only. Raw scrapes and management tokens stay out of artifacts.

The earlier local registration stopped at the eight-second HTTPS read deadline. Available evidence cannot determine Spring receipt, processing, response or commit. It does not establish a link to instrumentation. No local deployment was repeated.

## Exact consolidated candidate inventory

47 paths relative to `2fe1c04928575340ecfec36f71364067141e4d2a`. The previously reviewed 44 paths follow, with the three additions listed last.

#### Feature 19.2 and 19.2A acceptance documentation

- `finwallet-api/docs/feature-19-2-logging-and-correlation-verification.md`
- `finwallet-api/docs/feature-19-2a-correlation-correction.md`

#### Feature 19.3 application metrics and fixtures

- `finwallet-api/compose.yml`
- `finwallet-api/pom.xml`
- `finwallet-api/src/main/java/finwallet_api/common/security/LocalReadinessController.java`
- `finwallet-api/src/main/java/finwallet_api/funding/gateway/GatewayHttpAdapter.java`
- `finwallet-api/src/main/java/finwallet_gateway/GatewayApplication.java`
- `finwallet-api/src/main/java/finwallet_gateway/GatewayServer.java`
- `finwallet-api/src/main/resources/application.properties`
- `finwallet-api/src/main/java/finwallet_api/common/observability/ApplicationMetrics.java`
- `finwallet-api/src/main/java/finwallet_api/common/observability/ManagementToken.java`
- `finwallet-api/src/main/java/finwallet_api/common/observability/TechnicalMetrics.java`
- `finwallet-api/src/main/java/finwallet_api/common/security/FinwalletDependenciesHealth.java`
- `finwallet-api/src/main/java/finwallet_api/common/security/PrivateManagementSecurity.java`
- `finwallet-api/src/main/java/finwallet_gateway/GatewayManagement.java`
- `finwallet-api/src/test/java/finwallet_api/common/security/ManagementIntegrationTest.java`
- `finwallet-api/src/test/java/finwallet_api/common/security/ReadinessHealthTest.java`
- `finwallet-api/src/test/java/finwallet_gateway/GatewayManagementTest.java`

#### Feature 19.4 financial metrics and fixtures

- `finwallet-api/src/main/java/finwallet_api/common/observability/OperationalLog.java`
- `finwallet-api/src/main/java/finwallet_api/funding/gateway/GatewayWebhookController.java`
- `finwallet-api/src/main/java/finwallet_api/funding/service/FundingService.java`
- `finwallet-api/src/main/java/finwallet_api/funding/service/FundingSettlementService.java`
- `finwallet-api/src/main/java/finwallet_api/funding/service/RefundService.java`
- `finwallet-api/src/main/java/finwallet_api/reconciliation/service/LedgerReconciliationService.java`
- `finwallet-api/src/main/java/finwallet_api/transfer/controller/TransferController.java`
- `finwallet-api/src/main/java/finwallet_api/transfer/service/TransferService.java`
- `finwallet-api/src/test/java/finwallet_api/funding/FundingSettlementServiceTest.java`
- `finwallet-api/src/test/java/finwallet_api/funding/WithdrawalLifecycleIntegrationTest.java`
- `finwallet-api/src/test/java/finwallet_api/funding/gateway/ExternalGatewayIntegrationTest.java`
- `finwallet-api/src/test/java/finwallet_api/transfer/TransferConcurrencyTest.java`
- `finwallet-api/src/test/java/finwallet_api/transfer/TransferControllerValidationTest.java`
- `finwallet-api/src/test/java/finwallet_api/transfer/TransferReversalIntegrationTest.java`
- `finwallet-api/src/test/java/finwallet_api/transfer/TransferServiceTest.java`
- `finwallet-api/src/main/java/finwallet_api/common/observability/FinancialMetrics.java`
- `finwallet-api/src/main/java/finwallet_api/common/observability/TransactionCompletion.java`
- `finwallet-api/src/main/java/finwallet_api/common/observability/WithdrawalMetricsSnapshot.java`
- `finwallet-api/src/test/java/finwallet_api/common/observability/FinancialMetricsTest.java`
- `finwallet-api/src/test/java/finwallet_api/common/observability/WithdrawalMetricsSnapshotIntegrationTest.java`

#### Shared deployment and mandatory evidence

- `finwallet-api/scripts/ci/deployment_smoke.py`
- `finwallet-api/scripts/ci/required-tests.json`

#### Other associated documentation

- `finwallet-api/README.md`
- `finwallet-api/docs/feature-19-observability-plan.md`
- `finwallet-api/docs/feature-19-3-application-metrics-verification.md`
- `finwallet-api/docs/feature-19-4-financial-metrics-verification.md`

#### Feature 19.4A verification-only additions

- `.github/workflows/ci.yml` runs the focused verifier fixtures in the existing required deployment job.
- `finwallet-api/scripts/ci/deployment_financial_metrics_test.py` covers the corrected comparison functions.
- `finwallet-api/docs/feature-19-4a-financial-metrics-verification-correction.md` records evidence and the candidate inventory.

The already listed `finwallet-api/scripts/ci/deployment_smoke.py` contains the new live assertions. The consolidated hosted run must establish the outstanding live evidence on native Linux AMD64. The infrastructure security policy remains fail-closed with zero active exceptions.

## Hosted acceptance

[Run 48045893902, attempt 1](https://github.com/haujin-25/finwallet/actions/runs/48045893902) verified commit `d68d67f8dd3e7b0cbbeaab932d3b51a65a06a37d` on [draft PR #2](https://github.com/haujin-25/finwallet/pull/2). The synthetic pull-request merge checkout and the candidate had identical trees (`b1efe9bd4e29d09e34e3718aa17cbdd2f87469fa`). GitHub-hosted Ubuntu 24.04 image 20261129.29.1 ran native Linux AMD64 builds and deployment.

Pre-push verification passed 24 Python fixtures from `python3 -B -m unittest discover -s finwallet-api/scripts/ci -p '*test.py'` and 13 report verifier fixtures from the same command with `-p test_verify_reports.py`. Script syntax, actionlint and `git diff --check` passed. Pinned Trivy 0.76.2 found zero credentials across 510 checkout paths and no credential findings in downloaded hosted artifacts. The index was empty before staging the exact 47 paths.

| Job | Result | Runtime |
| --- | --- | ---: |
| Backend regression | Passed, 362 tests across the full run and 31 mandatory suites, zero failures/errors/skips | 1m 40s |
| Frontend regression | Passed frozen install, lint, TypeScript, 156 tests, 145 mandatory cases, compiled runtime checks | 59s |
| Dependency and secret verification | Completed, passed all five targets and zero findings | 27s |
| Docker build verification | Built and inspected all three images; completed all five image scans and rejected 134 blocking records | 1m 43s |
| Deployment topology verification | Passed | 5m 41s |
| Required verification | Rejected the image job result; the other four required results were successful | 2s |

Startup and infrastructure checks took 29.7s. Both migrations, TLS, restricted runtime privileges, Redis, registration, authentication and funding succeeded. The existing deposit/refund smoke including registration took 3.5s in aggregate. A standalone registration duration was not retained. Both private management endpoints returned authenticated HTTPS scrapes and liveness/readiness evidence, with unauthenticated, public listener, peer network and BFF exposure checks passing. The smoke saw representative HTTP, JVM/process, HikariCP, Lettuce, gateway and scheduled-task meters.

| Controlled observation | Hosted evidence |
| --- | --- |
| Deposit settlement | Committed delta +1, verification attempt +1, verified +1, age observations +1; 1.04639s and 0.569048s on the two separate controlled deposits matched their persisted lifecycles |
| Duplicate deposit evidence | Receipt duplicate +1, verified +1, committed settlement delta 0; one receipt and two balanced ledger legs |
| Transfer and replay | New posting +1, then posting delta 0 and replay +1; one attempt per request, same reference and unchanged ledger on replay |
| Refund | Committed delta +1, verification attempt +1, verified +1, age observations +1 at 0.328383s |
| Withdrawal | Reservation and dispatch each +1, settlement unchanged at reservation. Fresh pending snapshot of 1 before and after restart, unknown count and oldest unknown age 0 in the controlled PROCESSING state. The process-local reservation series reset. Definitive settlement, verification attempt, verified result and age observations each +1. The 120.693s timer matched the persisted lifecycle. The reservation closed with two balanced ledger legs. |
| Reconciliation | Fresh authoritative PASS with zero discrepancies; clean reconciliation timer count +1 and fresh successful/clean gauges |

Authenticated Spring-to-simulator retrieval and the independent signed callback each matched one operation-specific link. The response-based BFF check matched 15 links. Firefox 159.0 passed protected session, transfer history and logout isolation. Browser activity took 10.1s. Histories and balances persisted after safe migration reruns and restart. The disposable containers, volumes and networks were removed.

### Image policy evidence

Trivy 0.76.2 used vulnerability DB timestamp `2026-12-07T13:03:22.937858Z` and Java DB timestamp `2026-12-08T00:58:21.392359Z`. All application images passed Java 21.0.13.1, AMD64 and non-root UID:GID 10001:10001 inspection. The image report was complete and policy failed.

| Target | Image ID | Critical | High | Medium | Low | Unknown |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| backend | `sha256:e6b01fa990eac5267491e04cb271bb68130f2defdd6020bd19cd33c3c25e3430` | 0 | 0 | 139 | 29 | 0 |
| gateway | `sha256:a0417b01a1f61701965dfcd7e6dfe35504fde8ac33806898d651bd234c21589e` | 0 | 0 | 139 | 29 | 0 |
| migrator | `sha256:aa30479288a7c799bcaadf460705dc177065cd76b04f322073ed0192c6bd8454` | 0 | 0 | 138 | 29 | 0 |
| postgres | `sha256:52038f9623b193c40244a62b097ce6e229719fcbfa575fe930e358eecac7f1ff` | 4 | 123 | 265 | 215 | 16 |
| redis | `sha256:bb8953020f6597e47d5d699a9910a25d77a69608dbd58e0f722940598ed85fc0` | 0 | 7 | 11 | 10 | 0 |

- `postgres@sha256:0cb925629e7eb35c77276f3165440d1670c35c2ddbe92b346c579299b75a520f`

- `redis@sha256:7f7d30b7fdd09467bac58198a1f166dd69789d348d4fe859cccb20e0cf287fbe`

PostgreSQL accounts for 127 blockers and Redis accounts for seven. CVE-2026-6653 remains Critical and CVE-2026-137075 remains Medium under the current scan. Zero exceptions are active. Application release remains blocked.

The five open reliability findings remain gateway request timeout, Compose startup deadline, HTTP read deadline, local PostgreSQL bootstrap connectivity failure and intermittent Docker image build failure. None of those symptoms recurred in this hosted run. The targeted renewal of evidence does not establish their causes or resolution.

Feature 19.4A verification correction, Feature 19.3 hosted verification, Feature 19.4 implementation and deployment acceptance, and consolidated hosted verification are complete. Feature 19.5 can proceed separately from release.

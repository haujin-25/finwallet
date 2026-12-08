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

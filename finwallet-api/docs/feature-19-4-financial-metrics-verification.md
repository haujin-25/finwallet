# Feature 19.4 financial operational metrics

## Scope and transaction boundaries

Feature 19.3 supplies the private Micrometer registry, technical HTTP and gateway timers and scheduled-task observations. This phase adds financial lifecycle telemetry. The existing ledger, centralized audit events and reconciliation reports remain authoritative. The instrumentation adds no posting, reservation, provider, reconciliation or idempotency decision. It changes no route, credential, deadline, retry policy or schema.

The transfer service joins its owning write transaction. Funding reservation and refund creation are recorded from their existing write transactions. Reversals and definitive funding evidence operate through their existing independent write boundaries. The shared transaction-completion primitive now serves structured logging and financial meters. Callbacks register only on branches that post, replay or make an identified lifecycle transition. They record the observed outcome after completion, with no I/O to another service and no new database writes. On rollback a registered transition receives `rolled_back`. Unknown completion is explicit. Stopping after the database commit and before telemetry recording can lose a record. In-process meter failures are isolated. The metrics provide neither durable delivery nor exactly-once accounting.

## Meter inventory

Names shown are Micrometer names. Prometheus exposition turns dots into underscores and uses standard counter/timer suffixes. Counters/timers reset on restart.

| Meter | Type and unit | Boundary, meaning and cardinality |
| --- | --- | --- |
| `finwallet.transfer.attempts` | Counter, calls | One at the authenticated, bound transfer controller entry. Validation before entry and unauthenticated requests remain in technical HTTP metrics. No labels. |
| `finwallet.transfer.request` | Timer, seconds | Controller service-call duration including normal lock and transaction resolution time. `outcome` is accepted, conflict, insufficient_funds, rejected or failed. Accepted includes replay. Metric counts and latency are request observations, independently of ledger postings. At most five series dimensions before timer statistics. |
| `finwallet.financial.transitions` | Counter, observed transitions | `kind` is transfer, reversal, deposit, withdrawal or refund. `outcome` is posted, replayed, requested, reserved, dispatched, review_required, cancelled, expired, settled, definitive_failure, rolled_back or completion_unknown. Configuration-independent bound of 60 combinations with only supported branches emitted. |
| `finwallet.funding.settlement.age` | Timer, seconds | Instruction creation to the existing database resolution timestamp for newly applied definitive outcomes, emitted after commit. `kind` is deposit, withdrawal or refund and `outcome` is settled or definitive_failure, at most six combinations. Duplicate notification, repeated nonfinal evidence and rollback record no settlement age. Negative duration is omitted. This measures lifecycle age, distinct from the technical exchange timer. |
| `finwallet.provider.verification` | Counter, observations | One attempt at adapter verification, then verified, rejected, unavailable or error. The outcome is a bounded independent observation. Example denominator is only the attempt series. Verification means the supplied evidence matched the instruction. It says nothing about committed settlement. |
| `finwallet.provider.receipts` | Counter, observations | Duplicate or conflict based on the existing event adjudication, recorded after the receipt transaction commits. No provider references. |
| `finwallet.provider.notifications.rejected` | Counter, callback calls | Signed callback requests rejected before the settlement verifier, including excessive bodies and invalid envelopes or signatures caught by existing handling. No labels. |
| `finwallet.reconciliation.execution` | Timer, seconds | The full report operation through observed completion, or failed execution inside the report boundary. `outcome` is clean, discrepancies or failed, at most three combinations. Targeted provider/refund reconciliation is excluded. |
| `finwallet.reconciliation.discrepancies` | Gauge, count | Discrepancies in the last committed full report on this process. NaN before evidence exists. Successful runs replace the previous value even when nonzero. |
| `finwallet.reconciliation.last.success.timestamp.seconds` and `finwallet.reconciliation.last.clean.timestamp.seconds` | Gauges, Unix seconds | Latest completed report and latest completed zero-discrepancy report, independently. NaN before the first relevant report. Failures preserve both and preserve discrepancies. Evaluate freshness using the timestamp and expected manual cadence. No additional reconciliation executes for telemetry. |

### Lifecycle details

A transfer or reversal posting counts once, alongside existing two-leg ledger behavior. An idempotent replay never increments either posting series. Standalone reversals use their own kind. Deposit and refund instruction creation are distinct from settlement. A direct withdrawal or a refund requiring a debit hold emits reserved when the hold commits. A credit-only payout refund emits requested. Withdrawal dispatch emitted by the standalone claiming path, cancellation, expiry and transition to UNKNOWN are separate from terminal resolution. A simulated combined dispatch and settlement emits the outer lifecycle result rather than a second intermediate dispatch sample. Recorded cancellation denotes an explicit owner operation, and expiry denotes the scheduler's safe release of an undispatched hold. An existing UNKNOWN state does not generate another review transition. Only terminal evidence that actually updates the operation emits settlement or definitive failure.

The transition error series accounts for registered lifecycle intents whose owning unit failed or reported unknown completion. Failures before an intent is registered do not imply a transition and cannot inflate the outcome series. Transfer controller failures are measurable even before posting starts. Funding and refund request attempts and scheduled execution duration are already observable at the technical boundary and are not duplicated as financial volume. Provider identity, transaction amounts, wallet balances, route arguments, credentials, exception text and request, user, provider or financial identifiers are never labels.

### Database-derived withdrawal gauges

- `finwallet.withdrawals.pending` is the number of PENDING direct withdrawals in AWAITING_DISPATCH, PROCESSING or UNKNOWN. Refunds, including debit refunds, are excluded.
- `finwallet.withdrawals.unknown` counts the UNKNOWN subset. `finwallet.withdrawals.oldest.unknown.age.seconds` is elapsed wall-clock seconds since the first review-required timestamp among current UNKNOWN direct withdrawals, clamped to zero. Zero age for an empty set is only published from a fresh successful snapshot.
- `finwallet.withdrawals.snapshot.timestamp.seconds` is the last successful refresh and `finwallet.withdrawals.snapshot.truncated` indicates that the exact pending count crossed the cap of 10,000. An overflowed count is NaN rather than a misleading exact value. Oldest UNKNOWN age still uses the earliest indexed record.
- One SQL statement observes a consistent PostgreSQL snapshot with existing partial indexes for next-action and review timestamps. Each subquery caps returned rows at 10,001 and the JDBC statement timeout is two seconds. Work remains time-bounded if the planner has to filter rows that do not qualify. There is no schema or privilege change and the read acquires no wallet row locks.
- An independent single-thread worker starts after readiness for a process with an enabled management port and refreshes at a 60-second fixed delay. No scrape or application request triggers a query. Scrape reads an immutable local snapshot. Initialization is NaN, transient refresh failure preserves the last value and timestamp, and state values become NaN once the snapshot is 120 seconds old. The worker is shut down when the application closes.
- Counts represent shared database state. Multiple processes observing one database must not sum them. Use one fresh representative series per database or equivalent deduplication. Reconciliation gauges differ because they reflect the process where the authoritative report was requested.

The Feature 19.3 management access, token boundary and privacy rules continue to apply. No monitoring containers or financial amount/volume metrics are introduced.

## Verification

Run from the repository root unless noted:

```bash
# From finwallet-api, Java 21
./mvnw -B -ntp -Dmaven.repo.local=/tmp/finwallet-audit-maven '-Dtest=FinancialMetricsTest,OperationalLogTest' test
# From repository root with Homebrew libpq on PATH
CI_MAVEN_REPOSITORY=/tmp/finwallet-audit-maven CI_DIAGNOSTICS_DIR=/tmp/fw194-backend-final \
  bash finwallet-api/scripts/ci/local-backend.sh
python3 -B -m unittest discover -s finwallet-api/scripts/ci -p deployment_correlation_test.py
python3 -B -m unittest discover -s finwallet-api/scripts/ci -p test_verify_reports.py
actionlint
git diff --check
```

The focused recorder and shared operational log tests passed, including a throwing meter sink and absent, clean, discrepant and failed reconciliation observations. The backend suite exercises committed reservations, outer rollback without an actual hold, database-derived snapshot reconstruction, stale values after failure, transfer concurrency and conflict, reversal replay, verified deposit duplication, refund rollback and withdrawal cancellation, review and settlement. Existing persisted ledger, balances, audit and provider assertions remain. A separate synthetic scrape using the actual Prometheus registry verified committed transfer, deposit settlement-age and successful reconciliation meter names and labels. The six correlation fixtures, 13 backend report-verifier fixtures, actionlint, Python syntax and whitespace checks passed. The unchanged frontend and dependency set retain the Feature 19.3 and 19.2A verification evidence.

### Deployment smoke

The disposable native ARM64 attempt used the existing authenticated private management harness, the same compiled BFF and Playwright fixture as Feature 19.3, and the following command:

```bash
PLAYWRIGHT_BROWSERS_PATH=/tmp/fw186-browser-current/browsers \
  CI_DIAGNOSTICS_DIR=/tmp/fw194-smoke CI_KEEP_LOCAL_LOGS=1 \
  python3 -B finwallet-api/scripts/ci/deployment_smoke.py --platform linux/arm64 \
  --artifact /tmp/fw192-front.2dshHF/.output/server/index.mjs
```

The images rebuilt and both PostgreSQL instances, Redis, Spring and the simulator became ready. TLS, both migrators, restricted identities, protected write rejection and simulator TLS/authentication passed. Infrastructure checks took 82.2 seconds. The existing deposit/refund helper then hit the eight-second HTTPS read deadline on registration. The retained evidence establishes the client timeout and stage, with no confirmed server-side cause or successful registration acknowledgement. The financial scrape assertions, browser scenarios, restart and final deployment reconciliation were not reached. Cleanup removed the owned containers, volumes and networks. The local deployment was not repeated.

The gateway request timeout, Compose startup deadline, HTTP read deadline, local PostgreSQL bootstrap connectivity failure and intermittent Docker build failure remain open. The HTTP read deadline recurred in the local smoke. No deadlines or retries were changed. Application release remains blocked by the previous completed hosted image-policy evidence of 134 infrastructure records with zero active exceptions.

### Final verification and readiness

The final maintained backend rerun used the calendar-independent snapshot fixture. **362 tests passed with zero failures, errors or skips. Mandatory evidence passed across 31 suites.** Both snapshot integration tests executed, including rollback without a hold, database reconstruction, stale-data handling and recovery. Counters and timers appear only after their first recorded event. An absent series alone does not establish a zero event count.

**READY WITH PREREQUISITES.** The local backend contract and Prometheus exposition are verified. Deployment acceptance still requires the private scrape assertions, browser scenarios, restart and zero-discrepancy reconciliation to pass in one run. No hosted run, commit or push was performed. The earlier Feature 19.3 implementation and local evidence remain in the worktree.


## Consolidated pre-push review

The reviewed baseline is `2fe1c04928575340ecfec36f71364067141e4d2a` on `feature/19-observability`. No files were staged and no commit, push or hosted run followed this review.

The retained client traceback ends while reading the HTTP response status for the existing deposit/refund helper's registration. The eight-second client deadline expired before a response reached that client. Neither a registration-correlated Spring completion event nor a database read-back was retained. This does not establish whether Spring received the request, began registration, later produced a response or committed. The retained service log contains no explicit financial-meter error. That evidence does not establish the cause of the timeout. The disposable stack was cleaned up.

Fresh checks passed for seven focused Maven tests, six deployment correlation fixtures and thirteen mandatory-report fixtures. All existing mandatory cases remain, with 31 suites in the candidate policy. Trivy 0.76.2 scanned 508 checkout files with zero secret findings. Actionlint, Python and shell syntax validation and `git diff --check` passed. The full 362-test backend evidence and 156-test frontend evidence were reused. No deployment was attempted. The candidate retains private loopback management access and owning-transaction financial completion callbacks. The workflow, migrations, deadlines, retries, security gate and empty exception list remain in place.

### Blocking acceptance gap

The current smoke verifier checks a single pre-browser exposition after multiple operations. Its one posting, one replay and four attempts are valid process totals for the scripted transfers in the disposable environment. They do not verify that postings stayed unchanged across the replay itself. The deposit and refund assertions accept any positive total. There is no baseline or checked delta for those settlements. There is no direct-withdrawal lifecycle assertion, provider verification counter assertion, settlement-age validation or post-restart withdrawal snapshot check.

A deterministic probe called the actual verifier with only the asserted totals, zero withdrawal gauges and a positive timestamp. Both the pre-browser and post-reconciliation checks passed without those required observations. Missing asserted samples and NaN values were correctly rejected. The backend integration tests already cover negative rollback, duplicate evidence, stale snapshot handling and reconciliation failure. The confirmed gap is in live deployment evidence. It is not evidence of a faulty ledger, missing meter or failed hosted job.

A narrow follow-up would change only the deployment harness and focused fixtures. It would compare isolated pre/post operation samples, explicitly exercise or capture direct withdrawal and verified provider evidence, validate settlement ages and verify a fresh database-derived withdrawal snapshot after restart. It would retain authoritative reconciliation and the current management boundary. The existing deadline, retry and workflow trigger settings remain applicable. The consolidated commit and push are held pending approval of that verification-only work.

### Exact candidate inventory

These 44 paths were present during review. This report and the Feature 19.3 report were subsequently updated with the review outcome, without adding paths.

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

## Consolidated hosted verification

[Run 48045893902](https://github.com/haujin-25/finwallet/actions/runs/48045893902) passed Feature 19.4 deployment acceptance on GitHub-hosted Ubuntu 24.04 Linux AMD64. It ran candidate `d68d67f8dd3e7b0cbbeaab932d3b51a65a06a37d` with 362 backend tests, 31 mandatory backend suites, 156 frontend tests and 145 mandatory frontend cases. The corrected live deployment verified exact transfer, replay, deposit, refund, provider and withdrawal deltas, settlement ages, pending gauge reconstruction after restart and fresh authoritative reconciliation with zero discrepancies. All three correlation checks and browser scenarios passed. Required verification rejected the completed image policy result with 134 infrastructure blockers and zero exceptions. See the [Feature 19.4A correction and hosted evidence](feature-19-4a-financial-metrics-verification-correction.md#hosted-acceptance) for job timings, individual observations and image identities.

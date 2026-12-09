# Feature 19.5 distributed tracing

## Architecture and trust

The backend retains Spring MVC's existing Micrometer server observations for metrics. The request correlation filter wraps the actual servlet request and obtains its normalized route from Spring's matched handler. The JDK payment client and the simulator's JDK HTTP server have explicit instrumentation because the existing observations do not cover them. Node uses its request-scoped AsyncLocalStorage with a stand-alone OpenTelemetry tracer provider. FinWallet uses one tracing implementation across the three processes. Automatic instrumentation and the Micrometer tracing bridge would require additional boundary customization for ingress and attribute selection and would still leave the custom Java and Node HTTP boundaries to instrument.

Java uses the OpenTelemetry SDK trace module, resolving the API and SDK family through Spring Boot 4.1.2's BOM. The OpenTelemetry BOM version is explicitly aligned to 1.67.0 for the vendor fix to CVE-2026-118259. Its W3C propagator receives a single, bounded version-zero traceparent only. Node 22 uses the locked OpenTelemetry API 1.10.0 and maintained trace SDK 3.1.2. Neither provider is registered globally. [W3C Trace Context](https://www.w3.org/TR/trace-context/) · [OpenTelemetry advisory](https://github.com/open-telemetry/opentelemetry-java/security/advisories/GHSA-ccrj-gw8r-854m)

| Boundary | Trace behavior |
| --- | --- |
| Browser to Node and public Spring listener | New root and local sampling. Incoming trace headers and baggage are ignored. |
| Node to Spring | BFF CLIENT span is a child of its BFF SERVER span. Spring starts a separate root because the application session credential does not authenticate the BFF as a service. The Node HTTP wrapper strips traceparent, tracestate and baggage and keeps the validated Spring response-ID association. |
| Backend to simulator | A CLIENT span spans the JDK HTTP exchange and injects traceparent. The simulator first validates the existing service bearer and only then extracts context for its SERVER span. Invalid, duplicate, absent and unauthenticated context result in a locally sampled root. |
| Simulator signed callback | The outbox delivery and Spring callback are independent roots. The existing signed body is verified and the gateway links the two traces by validated response ID. Trace headers do not participate in callback authentication. |
| Scheduled jobs | Nonempty dispatch and expiry batches get independent INTERNAL roots. Each simulator outbox callback gets its own root. Empty polls and reconciliation snapshot refresh rely on existing metrics. Full reconciliation is visible through its normalized HTTP server span. No trace state is stored in the outbox or copied to worker threads. |

A trace ID identifies a causal chain and a span ID identifies one execution step. A parent span ID belongs to the immediate upstream span in that chain. Request IDs remain per service and correlation IDs retain their existing gateway trust rules. Idempotency keys and financial references stay in the application and audit domain. None of these diagnostic identifiers can authorize financial operations.

```text
Spring SERVER  POST /api/admin/funding/{reference}/gateway-reconcile   trace A, span 1, root
  Spring CLIENT  retrieve                                          trace A, span 2, parent 1
    Simulator SERVER  retrieve                                     trace A, span 3, parent 2

Gateway CLIENT callback, trace B root
  response ID associates it with a separate Spring SERVER callback, trace C root

BFF SERVER frontend_request, trace D root
  BFF CLIENT spring_api, trace D child
    response ID associates it with an independent Spring SERVER, trace E root
```

## Span and evidence contract

Spring names completed MVC spans with allowlisted methods and matched route templates, using a fixed fallback for unmatched requests. JDK and BFF operations have fixed names. Server and client failures mark transport exceptions and HTTP 5xx as errors. HTTP 4xx business and authentication outcomes keep the default span status. Synchronous servlet and client scopes close on return or exception. Node uses scoped asynchronous storage and ignores contexts after completion. Neither servlet async dispatch nor arbitrary background executor tasks inherit request spans.

Active trace and span IDs appear in allowlisted operational logs. They are absent from metric labels and public response bodies. A span describes an execution interval and cannot establish a financial commit. Transaction-aware logs and counters preserve their existing semantics. The ledger and authoritative reconciliation remain the financial sources of truth.

The SDKs record no raw URLs, queries, bodies, credentials, financial references, amounts, exception text, baggage or tracestate. PostgreSQL/Hikari and Lettuce stay observable through existing metrics, with SQL and Redis command spans deferred. Java bounds attribute values at 128 characters and both SDKs allow one attribute and zero events. Default root sampling uses a provisional 10 percent. Set `FINWALLET_TRACE_SAMPLE_RATE` to a number from 0 through 1. The gateway honors a valid sampling flag only after service authentication. Disposable smoke uses 1 for repeatable evidence.

`FINWALLET_TRACE_EVIDENCE=true` enables a maximum of 512 allowlisted completed-span records per process. Evidence contains operation, kind, generated trace and span identifiers, IDs for the existing safe log join, parent, duration and bounded status. Smoke retention reports only counts and pass/fail summaries. Runtime defaults disable completion output and there is no outbound exporter or collector. A future export integration needs separate endpoint authentication, TLS, redaction, a bounded queue and independent failure tests.

## Diagnosing an incident

Compare registration's server duration with pool acquisition and JVM metrics. Registration has no database or password hash subspan in this phase. For gateway timeouts, use the client span duration and status, then locate its authenticated simulator child when one exists. Compare settlement or scheduled dispatch spans with existing transition logs and metric ages. The original dispatch and a delayed callback have separate evidence; use the existing authoritative audit records when reconstructing financial history. An unexpected request parent on an independent job would indicate a scope error rather than proof of a financial issue.

## Verification

Fresh evidence is recorded below. The prior hosted baseline on run 48045893902 remains the accepted Feature 19.4A deployment evidence. The five open reliability findings are still the gateway timeout, Compose startup deadline, HTTP read deadline, local PostgreSQL bootstrap connectivity and intermittent Docker build failure. The latest hosted image scan had 134 infrastructure blockers and zero active exceptions. This phase does not change release policy.

### Automated evidence

| Check | Fresh result |
| --- | --- |
| Java tracing and structured logging | Six focused tests passed, including actual captured SDK parent/child spans and outbound W3C headers, remote trust and sampling, worker isolation and existing transaction-completion logs. |
| Full backend via `finwallet-api/scripts/ci/local-backend.sh` | 365 tests and 32 mandatory suites passed with zero failures, errors or skips, using disposable PostgreSQL and Redis and the existing restricted role. |
| Full frontend via `finwallet-frontend/scripts/ci/frontend.sh` | 158 tests across 17 files and 147 mandatory cases across 15 files. The clean frozen install, ESLint, TypeScript, production build and Node runtime policy gates passed. |
| Python verifier fixtures | 27 fixtures via `python3 -B -m unittest discover -s finwallet-api/scripts/ci -p '*test.py'` and 13 report-verifier fixtures via `-p test_verify_reports.py`. |
| Software composition and checkout security | `python3 -B finwallet-api/scripts/ci/security_scan.py` completed five required scans with Trivy 0.76.2 and database updated 2026-12-08 13:05:42 UTC. Zero findings on the patched graph, including zero credential findings across 517 checkout paths at scan time. |
| Workflow and whitespace | `actionlint` and `git diff --check` passed. |

The mandatory policies now require the Java SDK tracing suite and two Node tracing cases. The deployment job runs the trace fixtures before the existing browser and deployment check. Its fixture rejects invalid identifiers, absent spans, mismatched parents, unrelated traces, incomplete spans and incorrect callback roots. Spring-to-gateway capture checks exact parent span IDs. BFF fixtures exercise actual outgoing fetch options with synthetic context, test concurrent request isolation and check the validated response-ID link.

### Changed paths

- Maven `finwallet-api/pom.xml` and frontend `package.json` and `bun.lock` define the tracing dependencies.
- Backend `OperationalTracing.java`, `OperationalLog.java`, `AuditCorrelationFilter.java`, `GatewayHttpAdapter.java`, `GatewayDispatch.java` and `WithdrawalSweep.java` establish trace scopes and allowlisted diagnostic fields. Simulator `GatewayServer.java` handles authenticated extraction and independent delivery.
- Frontend `tracing.server.ts`, `request-diagnostics.server.ts`, `diagnostics.ts` and `spring-client.server.ts` scope SDK spans, isolate the Spring boundary and preserve existing diagnostic joins.
- `compose.yml`, `scripts/ci/deployment_smoke.py` and `scripts/ci/deployment_tracing.py` configure and verify private deployment evidence. `deployment_tracing_test.py`, `OperationalTracingTest.java`, `tracing.server.test.ts` and `request-diagnostics.server.test.ts` cover the contract. Both `required-tests.json` files and `.github/workflows/ci.yml` enforce the new fixtures.
- This report, the observability plan and changelog record the running architecture. The pre-existing local hosted-acceptance amendments for Features 19.3, 19.4 and 19.4A were preserved.

### Single native ARM64 deployment attempt

The verification used the compiled Node artifact from the clean frontend gate and the pinned Playwright Firefox installation:

```bash
PLAYWRIGHT_BROWSERS_PATH=/tmp/fw186-browser-current/browsers \
  CI_DIAGNOSTICS_DIR=/tmp/fw195-smoke CI_KEEP_LOCAL_LOGS=1 \
  python3 -B finwallet-api/scripts/ci/deployment_smoke.py --platform linux/arm64 \
  --artifact "$(cat /tmp/fw195-front-path)/.output/server/index.mjs"
```

The images rebuilt, both PostgreSQL instances and Redis became healthy, and TLS initialization and both migrators exited successfully. Actual restricted roles and write denials verified. Simulator TLS and rejection of invalid gateway authentication passed. Startup and infrastructure verification took 224.7 seconds, and the Compose startup deadline itself did not expire.

The existing deposit/refund helper then timed out while reading the HTTPS registration response status. The retained private diagnostics show the call from the registration helper through the HTTP response reader to TimeoutError. A successful registration response, transaction commit, or registration-linked server completion could not be established. The retained server diagnostics contain a completed sampled readiness span during startup, but no completed registration span. This is a recurrence of the existing HTTP read-deadline symptom. The result does not establish an underlying cause or a causal link to tracing.

The trace parent-chain and callback checks, BFF trace linkage, management and financial metric checks, browser scenarios, restart, withdrawal reconstruction and final authoritative reconciliation were not reached on this run. The prior Linux AMD64 acceptance for Feature 19.4A still applies to that earlier candidate. All disposable containers, volumes and networks were removed. The sanitized summary is at `/tmp/fw195-smoke/summary.txt`. The original smoke attempt was not retried. No hosted verification was requested or triggered for Feature 19.5.

**Readiness verdict — READY WITH PREREQUISITES.** The implementation and focused, complete regression and security gates passed locally. Feature 19.6 readiness still requires fresh live deployment tracing, metrics, browser, restart and reconciliation evidence on an authorized candidate. The application release remains blocked under the existing infrastructure image policy.

## Hosted acceptance candidate

The hosted review retained the application and dependency implementation. The verification-only change tightened response-ID shape validation, rejects missing BFF anchors and reused span IDs, and handles a malformed lookup root through the bounded assertion. Live scheduled evidence targets the nonempty gateway dispatch in the controlled deposit window. Withdrawal expiry is exercised separately by the existing mandatory withdrawal lifecycle regression, whose fixtures drive the real sweep. The deployment does not change expiry deadlines or mutate data to manufacture an expiry span.

Exact 30-path inventory relative to the approved baseline:

- `.github/workflows/ci.yml`
- `CHANGELOG.md`
- `finwallet-api/compose.yml`
- `finwallet-api/docs/feature-19-3-application-metrics-verification.md`
- `finwallet-api/docs/feature-19-4-financial-metrics-verification.md`
- `finwallet-api/docs/feature-19-4a-financial-metrics-verification-correction.md`
- `finwallet-api/docs/feature-19-5-distributed-tracing-verification.md`
- `finwallet-api/docs/feature-19-observability-plan.md`
- `finwallet-api/pom.xml`
- `finwallet-api/scripts/ci/deployment_smoke.py`
- `finwallet-api/scripts/ci/deployment_tracing.py`
- `finwallet-api/scripts/ci/deployment_tracing_test.py`
- `finwallet-api/scripts/ci/required-tests.json`
- `finwallet-api/src/main/java/finwallet_api/audit/service/AuditCorrelationFilter.java`
- `finwallet-api/src/main/java/finwallet_api/common/observability/OperationalLog.java`
- `finwallet-api/src/main/java/finwallet_api/common/observability/OperationalTracing.java`
- `finwallet-api/src/main/java/finwallet_api/funding/gateway/GatewayDispatch.java`
- `finwallet-api/src/main/java/finwallet_api/funding/gateway/GatewayHttpAdapter.java`
- `finwallet-api/src/main/java/finwallet_api/funding/service/WithdrawalSweep.java`
- `finwallet-api/src/main/java/finwallet_gateway/GatewayServer.java`
- `finwallet-api/src/test/java/finwallet_api/common/observability/OperationalTracingTest.java`
- `finwallet-frontend/bun.lock`
- `finwallet-frontend/package.json`
- `finwallet-frontend/scripts/ci/required-tests.json`
- `finwallet-frontend/src/lib/diagnostics.ts`
- `finwallet-frontend/src/lib/request-diagnostics.server.test.ts`
- `finwallet-frontend/src/lib/request-diagnostics.server.ts`
- `finwallet-frontend/src/lib/tracing.server.test.ts`
- `finwallet-frontend/src/lib/tracing.server.ts`
- `finwallet-frontend/src/services/api/spring-client.server.ts`

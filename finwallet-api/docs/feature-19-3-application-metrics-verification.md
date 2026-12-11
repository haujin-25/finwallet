# Feature 19.3 application metrics verification

## Implementation and boundaries

Spring Boot 4.1.2 resolves Actuator and the Prometheus registry through its own BOM, including Micrometer 1.17.2, Prometheus Java client 1.7.0 and Lettuce 7.5.2.RELEASE. The previous backend included Micrometer Observation but exposed no registry or management endpoints. This phase enables Boot's existing MVC, JVM, application startup, process, Hikari, Lettuce and scheduled-task observations. The JDK HTTP client requires a small explicit timer. The standalone simulator uses its own Micrometer registry and management listener instead of starting a second Spring application.

### Endpoint access

| Listener | Paths | Access |
| --- | --- | --- |
| Spring application TLS port | Existing opt-in `GET /health/ready` | Empty 200 or 503 for Compose, with no dependency details. Management paths return 403. |
| Spring management TLS loopback | `GET /actuator/health`, `/actuator/health/liveness`, `/actuator/health/readiness`, `/actuator/prometheus` | Dedicated bearer token, GET only, matching the actual management port and loopback local and remote addresses. Exact path allowlist. |
| Simulator application TLS port | Existing `GET /health/ready` and simulator operations | Existing readiness and provider authentication contracts. No scrape route. |
| Simulator management loopback | `GET /health/live`, `/health/ready`, `/metrics` | Dedicated bearer token, GET only. Uses the existing simulator TLS context when present. A standalone loopback-only non-TLS simulator uses loopback HTTP for management as well. |
| Browser-facing BFF | Existing application routes | No management proxy or new routes. |

Both management listeners default to disabled. Compose never publishes a management port or binds one to a service-network interface. Compose accepts `FINWALLET_BACKEND_MANAGEMENT_PORT` and `FINWALLET_GATEWAY_MANAGEMENT_PORT` with companion `FINWALLET_BACKEND_MANAGEMENT_TOKEN` and `FINWALLET_GATEWAY_MANAGEMENT_TOKEN`. Use independently generated 32–128 character URL-safe tokens from an untracked local environment. The processes consume their own ports and tokens through `FINWALLET_MANAGEMENT_PORT` and `FINWALLET_MANAGEMENT_TOKEN`. Port 0 is useful for isolated tests. Use dedicated fixed ports distinct from the application ports for local inspection. Application JWTs, provider credentials and browser sessions do not authorize management endpoints. Future out-of-process scraping needs a separately approved private path and credential strategy.

Actuator defaults to access `none`. Only health and the Prometheus scrape endpoint are read-only and exposed over HTTP. Endpoint discovery and JMX exposure are disabled. Environment, configuration, dump, loggers, shutdown and generic meter inspection routes are excluded. Neither health interface includes component names, exception messages or connection details. Readiness shares the existing backend wallet-schema query and Redis PING, and Boot's readiness state on both listeners. The simulator uses the same database probe for existing and private readiness. Liveness does not poll PostgreSQL, Redis or the gateway. A simulator outage remains a funding-path dependency and does not change global backend readiness. Existing Compose startup and probe ordering remain in effect.

## Technical metrics

Names below are Micrometer names. The Prometheus registry renders underscores and standard unit suffixes. Timers accumulate count and total elapsed seconds, report a windowed maximum, and reset with the process. Gauge values are current process state. Nothing here is authoritative accounting data.

| Meter | Kind | Tags and bounds |
| --- | --- | --- |
| `http.server.requests` | Timer | Known HTTP method or UNKNOWN, MVC route template or framework fallback, status and outcome. Drop error and exception labels. No raw paths or query strings. Cardinality is limited to deployed routes and bounded method/status/outcome. |
| `jvm.memory.*`, `jvm.gc.*`, `jvm.threads.*` | Gauges, counters, timers | JVM enumerated pools, kinds or causes where applicable. Standalone simulator binds memory and thread meters. |
| `process.cpu.*`, `system.cpu.*`, `process.uptime`, `application.started.time`, `application.ready.time` | Gauges | Process/system aggregates. Startup uses the fixed Boot application class. Simulator binds CPU and process uptime. |
| `hikaricp.connections.*`, `jdbc.connections.*` | Gauges, timer, counter | Pool or datasource name. Observe active, idle, max, pending, acquisition and timeouts for the configured backend pool. |
| `lettuce` | Framework command timer | Lettuce operation, Redis system identity and bounded none/failure result. Socket, peer and user labels are removed. No keys, arguments or values. Measurements cover command activity; no extra Redis monitoring commands or keyspace exporters. |
| `tasks.scheduled.execution` | Framework timer | Static scheduled class/method and bounded outcome. Job totals are executions, not number of processed financial records. |
| `finwallet.gateway.request` | Timer | Operation is dispatch, retrieve or callback. Result is HTTP status family, connect timeout, read timeout, connect error, interrupted or transport error. Maximum 30 operation/result combinations over the two applicable processes. |
| `finwallet.gateway.http.server`, `finwallet.gateway.scheduled` | Simulator timers | Fixed submit/lookup/other request category with status family or transport error, and outbox execution with completed/error. Neither meter reports financial outcomes. |

HTTP SLO buckets are 10, 50, 100, 250 and 500 ms, 1 and 3 s. Gateway HTTP exchange buckets are 25, 100, 250 and 500 ms, 1 and 3 s. These provisional boundaries show meaningful latency near ordinary service times and existing deadlines. Count gives volume and total seconds divided by count gives the interval mean when both are computed over that interval. Maximum indicates recent high latency. Cumulative buckets aggregate across instances and support approximate percentile queries. No client-side percentiles, blanket histogram enablement, timeout changes or performance claims.

```text
# Illustrative synthetic exposition
finwallet_gateway_request_seconds_count{operation="dispatch",result="2xx"} 1.0
finwallet_gateway_request_seconds_sum{operation="dispatch",result="2xx"} 0.08
finwallet_gateway_request_seconds_bucket{operation="dispatch",result="2xx",le="0.1"} 1.0
```

### Local inspection

Within the corresponding Compose container, with the token supplied through its environment and using the matching trusted certificate:

```bash
docker compose exec -T backend sh -c 'curl -fsS --cacert /trust/backend.pem -H "Authorization: Bearer $FINWALLET_MANAGEMENT_TOKEN" https://localhost:9091/actuator/prometheus'
docker compose exec -T gateway sh -c 'curl -fsS --cacert /trust/gateway.pem -H "Authorization: Bearer $FINWALLET_MANAGEMENT_TOKEN" https://localhost:9092/metrics'
```

Do not put credentials directly in a command or evidence artifact.

- Compare HTTP histogram changes across route templates with Hikari acquisition and gateway times when request latency rises.
- If Hikari pending rises while active approaches max, compare acquisition and timeouts to the same interval's traffic. These measurements alone do not establish why the pool saturated.
- Compare `connect_timeout` with `read_timeout` for gateway calls and use existing correlation records for individual exchange investigation.
- Compare heap use across GC cycles, collection pauses, CPU and thread counts when investigating memory pressure. Heap usage is not a measurement of container-wide memory.

Authoritative balances, ledger, audits, transaction boundaries and provider settlement are unchanged. Timers only observe elapsed time and status, with no network or financial writes from meter recording. The gateway measurement reports HTTP exchanges rather than successful deposits, withdrawals or refunds. Default SQL statement output is disabled. Feature 19.4 owns financial business metrics.

## References

- [Boot 4.1 metrics and binders](https://docs.spring.io/spring-boot/4.1/reference/actuator/metrics.html)
- [Boot 4.1 endpoint exposure and health groups](https://docs.spring.io/spring-boot/4.1/reference/actuator/endpoints.html)

## Automated verification

Run from the repository root unless indicated:

```bash
# In finwallet-api
./mvnw -B -ntp -Dmaven.repo.local=/tmp/finwallet-audit-maven '-Dtest=GatewayManagementTest,ReadinessHealthTest' test
# From repository root, with PostgreSQL client tooling on PATH
CI_MAVEN_REPOSITORY=/tmp/finwallet-audit-maven CI_DIAGNOSTICS_DIR=/tmp/fw193-backend-verified \
  bash finwallet-api/scripts/ci/local-backend.sh
# With the pinned Trivy executable on PATH
CI_MAVEN_REPOSITORY=/tmp/finwallet-audit-maven CI_DIAGNOSTICS_DIR=/tmp/fw193-security \
  python3 -B finwallet-api/scripts/ci/security_scan.py
python3 -B -m unittest discover -s finwallet-api/scripts/ci -p deployment_correlation_test.py
actionlint
git diff --check
```

- Focused management/readiness unit fixtures passed. Final disposable Maven regression passed **358 tests**, zero failures, errors or skips, and mandatory evidence across **29 suites**, including the four new cases. PostgreSQL/Redis readiness and privileges, current gateway correlation, financial posting and reconciliation regressions passed.
- Actual management integration tests verified port separation, rejection without the dedicated credential, authenticated scrape access, unavailable management paths, legacy and Actuator readiness going down on the same availability change, liveness remaining up, and generic health responses. Dynamic authenticated funding paths share the MVC template, while user and funding canaries, query strings and credentials are absent from the scrape. Hikari, JVM, process, startup, HTTP histograms and Redis timers appear in tested exposition.
- Initial regression exposed Lettuce's real meter name and default peer labels. The final filter uses the resolved meter name, preserves operation/system, reduces errors to a bounded label and excludes peer/user detail. The initial fixture failure is resolved in the passing final run.
- Trivy 0.76.2 dependency policy passed with complete five-target evidence, zero vulnerability findings and zero checkout credential findings. Database freshness was 2026-12-07 07:04:39 UTC. No infrastructure image assessment was repeated.
- The six existing deployment correlation fixtures, Python syntax validation, actionlint and whitespace checks passed. A fresh standalone request to the unchanged compiled Node BFF returned 404 for the management route. Frontend application code and BFF routing are unchanged. The latest hosted 156-test and production-build evidence is inherited from Feature 19.2A.

## Changed paths

- [finwallet-api/README.md](../README.md)
- [finwallet-api/compose.yml](../compose.yml)
- [finwallet-api/docs/feature-19-observability-plan.md](feature-19-observability-plan.md)
- [finwallet-api/pom.xml](../pom.xml)
- [finwallet-api/scripts/ci/deployment_smoke.py](../scripts/ci/deployment_smoke.py)
- [finwallet-api/scripts/ci/required-tests.json](../scripts/ci/required-tests.json)
- [finwallet-api/src/main/java/finwallet_api/common/security/LocalReadinessController.java](../src/main/java/finwallet_api/common/security/LocalReadinessController.java)
- [finwallet-api/src/main/java/finwallet_api/funding/gateway/GatewayHttpAdapter.java](../src/main/java/finwallet_api/funding/gateway/GatewayHttpAdapter.java)
- [finwallet-api/src/main/java/finwallet_gateway/GatewayApplication.java](../src/main/java/finwallet_gateway/GatewayApplication.java)
- [finwallet-api/src/main/java/finwallet_gateway/GatewayServer.java](../src/main/java/finwallet_gateway/GatewayServer.java)
- [finwallet-api/src/main/resources/application.properties](../src/main/resources/application.properties)
- [finwallet-api/src/main/java/finwallet_api/common/observability/ApplicationMetrics.java](../src/main/java/finwallet_api/common/observability/ApplicationMetrics.java)
- [finwallet-api/src/main/java/finwallet_api/common/observability/ManagementToken.java](../src/main/java/finwallet_api/common/observability/ManagementToken.java)
- [finwallet-api/src/main/java/finwallet_api/common/observability/TechnicalMetrics.java](../src/main/java/finwallet_api/common/observability/TechnicalMetrics.java)
- [finwallet-api/src/main/java/finwallet_api/common/security/FinwalletDependenciesHealth.java](../src/main/java/finwallet_api/common/security/FinwalletDependenciesHealth.java)
- [finwallet-api/src/main/java/finwallet_api/common/security/PrivateManagementSecurity.java](../src/main/java/finwallet_api/common/security/PrivateManagementSecurity.java)
- [finwallet-api/src/main/java/finwallet_gateway/GatewayManagement.java](../src/main/java/finwallet_gateway/GatewayManagement.java)
- [finwallet-api/src/test/java/finwallet_api/common/security/ManagementIntegrationTest.java](../src/test/java/finwallet_api/common/security/ManagementIntegrationTest.java)
- [finwallet-api/src/test/java/finwallet_api/common/security/ReadinessHealthTest.java](../src/test/java/finwallet_api/common/security/ReadinessHealthTest.java)
- [finwallet-api/src/test/java/finwallet_gateway/GatewayManagementTest.java](../src/test/java/finwallet_gateway/GatewayManagementTest.java)

The two existing Feature 19.2 and 19.2A reports remain as local changes from the previous phase.

## Single deployment verification

Run from the Feature 19 worktree with the pinned Node executable on PATH, the existing Playwright browser installation and the unchanged compiled BFF:

```bash
PLAYWRIGHT_BROWSERS_PATH=/tmp/fw186-browser-current/browsers \
  CI_DIAGNOSTICS_DIR=/tmp/fw193-smoke CI_KEEP_LOCAL_LOGS=1 \
  python3 -B finwallet-api/scripts/ci/deployment_smoke.py --platform linux/arm64 \
  --artifact /tmp/fw192-front.2dshHF/.output/server/index.mjs
```

The single serial native ARM64 smoke passed. Compose rebuilt the images, both migrators and TLS initialization exited zero, and the infrastructure stage completed in 149.9 seconds. Both runtime identities and SQLSTATE 42501 privilege denials verified. The deployed private management checks passed authenticated HTTPS health and Prometheus scrapes in each service namespace and denied unauthenticated requests, the public backend listener, peer-network access and the browser-facing BFF route. Scrapes verified actual HTTP, JVM, Hikari and gateway exchange data, with simulator HTTP and scheduled timers and no smoke canaries in the checked metrics.

Registration, authentication, 1,000-sen deposit, 250-sen partial refund, signed evidence replay, transfers and idempotency passed. One backend-to-simulator retrieval and one callback response link matched. All three browser scenarios passed. The browser verified 675/325 sen, two balanced transfer journals and one revoked refresh family. Fifteen BFF response links matched. Migration rerun and service restart preserved histories and balances. Financial reconciliation passed with **zero discrepancies**, and the owned stack's containers, networks and volumes were removed.

The separate gateway request timeout, Compose startup deadline, HTTP read deadline, local PostgreSQL bootstrap connectivity failure and intermittent Docker image build failure remain open. None recurred in this phase's successful deployment. Read timing, transport categories, startup duration and pool instrumentation provide additional evidence for future incidents without establishing the cause of earlier failures. Release remains blocked by the latest hosted image-policy evidence of 134 infrastructure records with zero active exceptions. Feature 19.3 verified the new dependency set locally and did not run a new hosted image-security assessment.

**Readiness verdict — READY TO PROCEED TO FEATURE 19.4.** Feature 19.3 is uncommitted in the approved worktree. No hosted execution or application release was authorized.


## Consolidated hosted review status

Hosted verification is pending. The consolidated candidate review confirmed that the current deployment script could pass without the required financial meter baselines and post-restart withdrawal snapshot evidence. The earlier native ARM64 deployment result remains valid for Feature 19.3. No new hosted run was triggered. See the [consolidated pre-push review and exact inventory](feature-19-4-financial-metrics-verification.md#consolidated-pre-push-review).

## Consolidated hosted verification

[Run 48045893902](https://github.com/haujin-25/finwallet/actions/runs/48045893902) passed Feature 19.3 deployment acceptance on GitHub-hosted Ubuntu 24.04 Linux AMD64. It ran candidate `d68d67f8dd3e7b0cbbeaab932d3b51a65a06a37d` with 362 backend tests, 31 mandatory backend suites, 156 frontend tests and 145 mandatory frontend cases. The hosted deployment verified private authenticated management, liveness/readiness, representative technical meters and rejection of unauthenticated, public listener, peer network and BFF exposure. All three correlation checks and browser scenarios passed. Required verification rejected the completed image policy result with 134 infrastructure blockers and zero exceptions. See the [Feature 19.4A correction and hosted evidence](feature-19-4a-financial-metrics-verification-correction.md#hosted-acceptance) for job timings, individual observations and image identities.

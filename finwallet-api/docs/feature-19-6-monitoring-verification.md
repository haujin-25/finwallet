# Feature 19.6 secure optional monitoring

## Topology and credentials

Use `compose.yml` on its own for ordinary FinWallet. To enable monitoring, apply `compose.monitoring.yml` and choose the `monitoring` profile. The overlay adds no application readiness dependency on either monitoring service.

Backend and simulator management continue to default to disabled, loopback-only listeners in the base deployment. The overlay binds each management listener specifically to its address on the dedicated internal scrape network. Prometheus has the only approved remote scrape source address. Each service requires its own bearer token and trusted TLS. The remote source can scrape metrics only. An operator inside the service namespace can still use the same authenticated management health endpoints over its matching interface. Payment and data listeners and their networks retain their original roles.

| Interface | Access |
| --- | --- |
| Backend management | 172.30.196.2:9091 on the scrape network, TLS name backend |
| Simulator management | 172.30.196.3:9092 on the scrape network, TLS name gateway |
| Prometheus scraper | 172.30.196.4 on the scrape network, separate per-target file credentials |
| Prometheus query interface | 172.30.196.18:9090 on the internal UI network only, no host publication |
| Grafana | Host loopback port 3001 by default, local administrator login, anonymous access and signup disabled |

The two fixed /28 ranges are dedicated local Compose networks. Check for subnet overlap with other Docker projects. Anyone with Docker administrator privileges can access containers and mounted secrets. The configuration relies on that trusted local operator boundary. The scrape network and browser-facing interfaces cannot directly reach the Prometheus query listener. The BFF uses its existing application routing and does not proxy management.

Prometheus verifies the existing service certificates using read-only mounted trust files and the deployed TLS names. Each token file is mounted only where used. Grafana gets a different administrator password file. No credential is provisioned in a dashboard or URL. There is no remote write, administrative TSDB endpoint, trace collector, log collector or alerting configuration.

## Launch and stop

From `finwallet-api`, load the normal Compose settings first. Generate private local credentials outside the checkout:

```bash
umask 077
observability_secrets=$(mktemp -d)
for secret in backend_scrape gateway_scrape grafana_admin; do
  openssl rand -hex 32 > "$observability_secrets/$secret"
  chmod 0444 "$observability_secrets/$secret"
done
export FINWALLET_BACKEND_SCRAPE_FILE="$observability_secrets/backend_scrape"
export FINWALLET_GATEWAY_SCRAPE_FILE="$observability_secrets/gateway_scrape"
export FINWALLET_GRAFANA_ADMIN_FILE="$observability_secrets/grafana_admin"
docker compose -f compose.yml -f compose.monitoring.yml --profile monitoring pull prometheus grafana
docker compose -f compose.yml -f compose.monitoring.yml --profile monitoring up -d --build
```

The parent directory remains mode 0700 so other host users cannot traverse it. The mounted files are readable by the non-root service identities. Keep the files mounted while the project runs. Visit `http://127.0.0.1:3001` and log in as `admin` using the local administrator credential. The password file initializes the first Grafana database. Change an existing account through Grafana's normal administrator procedures.

Stop only the monitoring consumers with `docker compose -f compose.yml -f compose.monitoring.yml --profile monitoring stop prometheus grafana`. To remove the monitoring listeners, stop and remove the overlay services as part of a planned configuration change and recreate the application using only `compose.yml`. Use `down` without `--volumes` to preserve existing named volumes. The CI disposable project uses volume removal for its own resources only.

Prometheus samples every 15 seconds with a 5-second scrape timeout. A named volume retains data up to one day or the configured 512 MB retention size. Grafana reconstructs three dashboards and the Prometheus data source from version control and retains its local state in its own volume. Both services have provisional 512 MiB memory limits. These bounds have no production load validation.

## Dashboard queries and interpretation

| Dashboard | Panels and use |
| --- | --- |
| Application Overview | Check target health, server throughput and 4xx versus 5xx rates by normalized route or status. Compare backend latency and gateway exchanges with scheduled execution count and mean duration. The HTTP and gateway p95 use actual cumulative buckets. |
| Financial Operations | Compare request attempts with committed transfers, reversals, replay and bounded rejection outcomes. Observe deposit, refund, reservation, dispatch and settlement separately. Review provider verification, duplicates, settlement age, pending and unknown gauges, snapshot freshness and reconciliation outcomes. |
| Runtime and Infrastructure | Investigate JVM memory, GC and threads, process CPU and uptime, backend HikariCP pool saturation and acquisition, Lettuce operation timing, startup duration and scrape health. Pool and Redis observations are client-side. The dashboards do not collect PostgreSQL-wide connections, Redis server CPU, or host-level resource measurements. |

Examples:

```promql
histogram_quantile(0.95, sum by (le, uri) (rate(http_server_requests_seconds_bucket{job="finwallet-backend"}[5m])))
finwallet_financial_transitions_total{job="finwallet-backend",kind="withdrawal",outcome="settled"}
time() - finwallet_reconciliation_last_success_timestamp_seconds{job="finwallet-backend"}
```

Five-minute rate windows tolerate ordinary scrape variance and use Prometheus counter reset handling. Financial event panels show process-local cumulative observations and may reset on restart. A missing denominator or no operations leaves the mean undefined. The ledger and authoritative reconciliation remain the financial record.

The current withdrawal panels use the individual backend snapshot series, require scrape health and suppress samples once the database snapshot is 120 seconds old. Snapshot age and truncation are independently visible. A failed refresh retains the last success until it expires. NaN, missing and stale results remain unavailable. A reported zero requires a healthy, fresh observation. The last discrepancy panel explicitly describes a historical result and shows the last successful execution age separately. The supported deployment has one backend observer of the shared database. The queries intentionally avoid summing standby or replicated observations.

## Images and verification policy

Prometheus 3.13.5 is a published image in the 3.13 LTS line. The registry lookup did not provide the newer 3.13.6 tag for this installation. Grafana uses the maintained 13.2.8 patch line. The Compose overlay pins each immutable index and the registry exposed both Linux AMD64 and ARM64 manifests. [Prometheus releases](https://prometheus.io/download/) · [Grafana patch support](https://grafana.com/docs/grafana/latest/upgrade-guide/when-to-upgrade/) · [Grafana vendor images](https://hub.docker.com/r/grafana/grafana/tags?ordering=last_updated)

Mandatory image assessment now requires exactly seven targets. Backend, simulator, migrator, PostgreSQL and Redis retain their existing scan requirements. Prometheus requires Go binary inventory. Grafana requires OS package and Go binary inventory. All new targets use the existing policy, freshness checks and complete evidence requirement. A missing image or required package inventory fails the gate. Prometheus may have no identified OS package database. In that case the report discloses this explicitly. No exceptions are active.

## Verification evidence

- The focused expiry run used the existing eligible-withdrawal fixture and actual sweep. The fixture checked financial expiry, released reservation and restored the unrelated caller context. The verifier captured a completed INTERNAL root with valid identifiers, no parent and only allowlisted fields. It matched the worker's operational log with the completed SDK span. The ordinary full backend regression then passed 365 tests and 32 mandatory suites.
- The existing 158-test frontend result remains applicable because frontend implementation and dependencies are unchanged.
- Docker rendered base and monitoring Compose configurations. The pinned image's promtool accepted the scrape configuration and parsed all 43 provisioned expressions. The Python fixtures check exact healthy targets, fail on missing or non-finite results and reject unsupported metrics, inappropriate histogram use, rate or sum on financial gauges, and zero-filled unavailable data.
- The one native ARM64 smoke rebuilt the application images. Startup, migrations, restricted database permissions, Redis and trusted gateway TLS passed in 36.8 seconds. The existing deposit and refund workflow passed in 5.6 seconds with Prometheus and Grafana still stopped.
- The subsequent monitoring start command exceeded its existing subprocess budget before either monitoring service appeared in the retained service status. The diagnostic capture does not establish whether image acquisition or another startup step consumed the budget. Cleanup removed the disposable project. The harness now separates pinned image acquisition from startup so a future attempt can localize failures without extending application deadlines. The corrected harness has not been rerun in a full deployment.
- Authenticated Prometheus scrapes, actual Grafana startup and representative panel queries, monitoring persistence, later financial and correlation checks, browser scenarios, restart, live expiry-worker evidence and final authoritative reconciliation were not reached on this attempt. The accepted Feature 19.5 hosted run remains evidence for its earlier deployment and yielded zero discrepancies. No dashboard screenshots were captured.

The completed expiry-worker fixture closes the deterministic prerequisite. The optional deployment still lacks fresh live expiry-worker evidence. The next monitoring deployment runs an isolated synthetic PROCESSING withdrawal after the original restart and reconstruction checks. It seeds the single fixture's eligibility column using the existing integration-test technique and leaves production schedules and deadline policy intact. The actual worker must move it to UNKNOWN, preserve the hold, emit a completed independent SDK root associated with the worker log, and record the review transition. The simulator's existing delayed signed result then settles it through the real callback before the authoritative reconciliation. The ARM64 attempt stopped before this added check and provides no live expiry evidence.

The HTTP read deadline, gateway timeout, Compose startup deadline, PostgreSQL bootstrap connectivity and intermittent Docker build failure remain open. The local monitoring timeout is a separate observed stage. The previous hosted inventory reported 134 infrastructure blockers. Any claim about current vulnerabilities requires complete fresh scan evidence.

**Readiness — READY WITH PREREQUISITES.** Local configuration and focused expiry-worker tracing verified. Live monitoring and full tracing deployment acceptance remain incomplete.

## Additional local checks

The post-regression focused JUnit check passed the two new source-binding and bounded token-file cases and the existing gateway management case. The final mandatory manifest retains every earlier case and adds those two management cases. The CI also requires the real completed expiry fixture before the full backend suite. The local Python suites passed 43 fixtures with script syntax, actionlint and whitespace checks. The pinned checkout scan found zero credential findings across 531 paths.

The first attempts to acquire the Trivy vulnerability database failed with temporary disk exhaustion. An isolated serial assessment then completed all four pinned external ARM64 targets using Trivy 0.76.2 and the database updated 2026-12-10 01:14:34 UTC. PostgreSQL reported 131 blocking records, Redis seven, Prometheus four and Grafana ten. Policy rejected the 152 records. The new monitoring image findings are release blockers. Evidence is retained in `/tmp/fw196/security-images-final/security-report.json`.

## Changed paths (30)

- `.github/workflows/ci.yml`
- `finwallet-api/README.md`
- `finwallet-api/compose.monitoring.yml`
- `finwallet-api/docs/feature-19-5-distributed-tracing-verification.md`
- `finwallet-api/docs/feature-19-6-monitoring-verification.md`
- `finwallet-api/docs/feature-19-observability-plan.md`
- `finwallet-api/monitoring/dashboards/finwallet-application.json`
- `finwallet-api/monitoring/dashboards/finwallet-financial.json`
- `finwallet-api/monitoring/dashboards/finwallet-runtime.json`
- `finwallet-api/monitoring/prometheus.yml`
- `finwallet-api/monitoring/provisioning/dashboards/finwallet.yml`
- `finwallet-api/monitoring/provisioning/datasources/prometheus.yml`
- `finwallet-api/scripts/ci/backend.sh`
- `finwallet-api/scripts/ci/container_images.py`
- `finwallet-api/scripts/ci/deployment_smoke.py`
- `finwallet-api/scripts/ci/deployment_tracing.py`
- `finwallet-api/scripts/ci/monitoring_config.py`
- `finwallet-api/scripts/ci/monitoring_smoke.py`
- `finwallet-api/scripts/ci/monitoring_test.py`
- `finwallet-api/scripts/ci/required-tests.json`
- `finwallet-api/scripts/ci/security_scan.py`
- `finwallet-api/scripts/ci/verify_expiry_trace.py`
- `finwallet-api/src/main/java/finwallet_api/common/observability/ManagementAccess.java`
- `finwallet-api/src/main/java/finwallet_api/common/observability/ManagementToken.java`
- `finwallet-api/src/main/java/finwallet_api/common/security/PrivateManagementSecurity.java`
- `finwallet-api/src/main/java/finwallet_gateway/GatewayApplication.java`
- `finwallet-api/src/main/java/finwallet_gateway/GatewayManagement.java`
- `finwallet-api/src/main/resources/application.properties`
- `finwallet-api/src/test/java/finwallet_api/common/observability/ManagementAccessTest.java`
- `finwallet-api/src/test/java/finwallet_api/funding/WithdrawalLifecycleIntegrationTest.java`

## Final image evidence disposition

| Fresh native ARM64 assessment | Critical blockers | High blockers |
| --- | ---: | ---: |
| PostgreSQL | 4 | 127 |
| Redis | 0 | 7 |
| Prometheus | 0 | 4 |
| Grafana | 0 | 10 |

The pinned Prometheus image had two distinct advisory IDs across four records. The pinned Grafana image had six distinct IDs across ten records. These are scanner records for exact images and can include more than one installed package per advisory. The complete external image report also records Moderate, Low and Unknown results where present. The 152 blockers are an observed policy result, without exceptions.

The separate image-only verifier passed filtered build-context checks and built and inspected the backend, gateway and migrator on ARM64 with Java 21.0.13.1 and UID:GID 10001:10001. The seven-target attempt stopped during scanner database initialization with Trivy exit 1 before recording any image scan. The bounded wrapper did not preserve the subprocess error details for that attempt. Earlier isolated database downloads did explicitly report local disk exhaustion. It is unknown whether the final attempt shared the same cause. The complete four-target policy rejection remains valid. There is no fresh application-image vulnerability verdict for this phase, and the seven-target gate correctly failed closed rather than treating the missing evidence as a pass.

No hosted workflow was triggered and no changes were staged, committed or pushed.

## Consolidated hosted candidate review

The single ARM64 attempt confirmed the original deposit and partial refund before timing out in `docker compose … up -d prometheus grafana`. This command had the harness's 30-second default subprocess deadline. Neither monitoring service appeared in the subsequent project status. Retained diagnostics do not confirm acquisition completion, transient container creation or process start. Readiness checks were not reached. Cleanup removed the disposable resources. The candidate separately times pinned image acquisition, container startup and readiness. This stage separation improves diagnosis and does not establish the cause of the earlier timeout.

The verification-only review closed gaps in live evidence. It requires actual HTTP throughput and histogram observations and both JVM heap series, executes representative provisioned queries, attempts private peer scrapes with the correct short-lived test credential supplied over standard input, verifies the snapshot value and freshness together, and proves both a stored Grafana user preference and historical Prometheus data across restart. The Grafana preference probe uses the documented local user API. [Grafana preferences API](https://grafana.com/docs/grafana/latest/developer-resources/api-reference/http-api/api-legacy/preferences/)

The exact changed-path inventory above remains the reviewed 30 paths. The three dashboards, application implementation, monitoring topology, financial and security controls, existing time budgets and policy remain as reviewed.

### Hosted outcome

[Run 48707645462, attempt 1](https://github.com/haujin-25/finwallet/actions/runs/48707645462) verified commit `e986d54edc2f1aa7b652427e8b6fd4bbc7101f35` on [draft PR #2](https://github.com/haujin-25/finwallet/pull/2). GitHub-hosted Ubuntu 24.04 Linux AMD64 checked out merge tree `94de94034c986c04371801f1ed525b75ecef4e8e`, identical to the candidate tree.

Pre-push checks passed the actual focused expiry-worker integration, three management tests, 44 Python fixtures, Compose and provisioning validation, all 43 PromQL expressions, syntax, actionlint and whitespace checks. The final backend policy required 33 suites and 204 named cases. The pinned checkout scan found zero credentials across 531 paths. A pinned scan of the sanitized hosted artifacts also found zero credentials.

| Job | Duration | Outcome |
| --- | --- | --- |
| Backend regression | 32s | Unexpected Flyway bootstrap failure after successful PostgreSQL and Redis connectivity and role creation. The retained summary has no Maven cause. The expiry fixture and full final backend suite were not reached in this job. |
| Frontend regression | 55s | Passed 158 tests and 147 mandatory cases, frozen install, lint, types, build and runtime checks. |
| Dependency and secret verification | 26s | Passed all five targets with no findings. |
| Docker build verification | 1m 36s | All three builds and inspections passed. Seven scans completed. Policy rejected 162 blocking records. |
| Deployment topology verification | 2m 31s | Unexpected Compose monitoring container startup failure. |
| Required verification | 2s | Failed on backend bootstrap, monitoring deployment and completed image policy rejection. |

Deployment rebuilt the images and completed migrations, TLS, gateway authentication, Redis and restricted-role verification in 38.5s. Registration and the existing deposit/refund workflow completed in 4.6s without monitoring. Image acquisition succeeded in 14.6s. The Compose start command then failed with CalledProcessError. Grafana was running with readiness unconfirmed, and Prometheus was in the created state. The bounded artifact does not contain daemon stderr or establish a cause. Hosted readiness, authenticated scrapes, peer denial and dashboard queries, monitoring persistence, later tracing and financial checks, browser scenarios, restart reconstruction, live expiry and fresh reconciliation were not reached. No screenshots were captured. Cleanup removed the disposable project.

This differs from the earlier local timeout, which did not establish acquisition completion. The earlier registration read-deadline cause remains unknown. The five existing reliability findings remain open alongside the separate monitoring startup observation. No workflow was rerun.

Trivy 0.76.2 reported CVE-2026-136270 in three installed Ubuntu packages per application image. The vulnerability database was updated 2026-12-11 01:20:18 UTC and Java database 2026-12-11 01:00:42 UTC. Zero exceptions were active.

| Target | AMD64 image ID | Critical | High | Medium | Low | Unknown |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| backend | `sha256:030c9dd60100aa16daca30a7e007545530a92e99d16d1d96583556ba8a6949cf` | 0 | 3 | 148 | 29 | 0 |
| gateway | `sha256:5db7df30a267f92d6df93b01091bc0f13f10e8ea4ec6dd47663a1f74e643dac4` | 0 | 3 | 148 | 29 | 0 |
| migrator | `sha256:bf3915fe765556eaf5f0a48599b07271315a37dc9315dafe32f11aa0ea31ad8b` | 0 | 3 | 147 | 29 | 0 |
| postgres | `sha256:52038f9623b193c40244a62b097ce6e229719fcbfa575fe930e358eecac7f1ff` | 4 | 126 | 266 | 215 | 36 |
| redis | `sha256:bb8953020f6597e47d5d699a9910a25d77a69608dbd58e0f722940598ed85fc0` | 0 | 7 | 11 | 10 | 0 |
| prometheus | `sha256:1ba6092485e679637f4d2fb8f2e0d83706bec6b139908a1f9910d9b424e80941` | 0 | 6 | 7 | 0 | 18 |
| grafana | `sha256:f1dd65ff10c3663ebbc4e0b72ef1206f1d114028093a8a08546638901d0a4464` | 0 | 10 | 26 | 10 | 114 |

**Disposition.** Feature 19.6 implementation submitted. Hosted verification and deployment acceptance remain incomplete. Application release remains blocked. Feature 19.7 is not ready.

The [Feature 19.6A investigation](feature-19-6a-startup-failure-investigation.md) records successful focused bootstrap and Prometheus reproductions and prepares bounded startup diagnostics. The hosted failure causes and deployment acceptance remain open.

The corrective run failed at Compose configuration and image rebuild before monitoring or deployment acceptance checks. See the [authorized hosted reverification](feature-19-6a-startup-failure-investigation.md#authorized-hosted-reverification).

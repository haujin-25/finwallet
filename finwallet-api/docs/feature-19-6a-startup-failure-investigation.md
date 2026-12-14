# Feature 19.6A startup failure investigation

## Hosted failure reconstruction

The diagnostic sources are the completed [hosted run 48707645462](https://github.com/haujin-25/finwallet/actions/runs/48707645462), its sanitized backend and deployment summaries, and the complete image assessment retained for that run.

| Job | Exact failing action | Last established evidence | Classification |
| --- | --- | --- | --- |
| Backend regression | From `finwallet-api`, isolated environment and `./mvnw -B -ntp -Dtest=FinwalletApiApplicationTests test` | PostgreSQL SELECT, Redis PING, role creation and a fixture-role SELECT succeeded. Exit 1 was recorded after 32 seconds total job time. | Insufficient diagnostics. No retained Maven, JDBC or Flyway error establishes a dependency, configuration, authorization or migration cause. No launcher deadline applies to this command. |
| Deployment topology | Owned project and monitoring profile, `docker compose … up -d --no-deps --pull never prometheus grafana`, with the existing 30-second subprocess budget | The application passed startup and migrations, trusted TLS, restricted roles and the initial deposit/refund. The separate pull completed in 14.6 seconds. Grafana was running with readiness unconfirmed, and Prometheus was created. Cleanup succeeded. | A nonzero Compose exit was caught as CalledProcessError. Numeric exit and daemon details were discarded. This is a startup command failure before readiness, with no established runtime, mount or network cause. |

The regression bootstrap creates an empty runner-local `finwallet_ci` PostgreSQL database with a NOINHERIT fixture login that owns the database and public schema. It provisions a distinct restricted runtime role and launches the Spring context against the fixture login over loopback. The versioned migrations execute as part of the context startup. Runtime grants are applied after it succeeds. The process starts in the API directory with a clean environment and explicitly selected datasource and Redis addresses.

The successful Compose path uses separate backend and simulator databases and dedicated migration logins on their respective internal networks. It runs the packaged Flyway entry point from the migrator image and then applies restricted runtime grants through psql. The backend subsequently runs with its restricted credential and Flyway disabled. That success does not exercise the Maven context, runner dependency resolution, or runner-local PostgreSQL fixture path. The Feature 19.6 launcher added focused expiry tracing after bootstrap and grants. The failing bootstrap command, role setup and sequencing match the previous successful Feature 19.5 launcher. Management listeners are disabled by default. No evidence ties the new management implementation to the hosted failure.

The pinned Prometheus 3.13.5 index was scanned for Linux AMD64 on the hosted run. Compose starts its image entry point as the vendor user with the committed config, binds the query listener to the UI interface and assigns static addresses on both internal networks. The storage volume mounts at `/prometheus`. The TLS certificate directory is mounted read-only and each scrape token is supplied through a dedicated read-only file mount. Prometheus has no host publication or Compose healthcheck. Grafana has a loopback host publication and a separate secret and storage volume. Pull and startup were separated after the ARM64 timeout. The earlier combined command expired before either monitoring service appeared in the retained state. The hosted command exited after successful acquisition and container creation. A shared root cause is unestablished.

## Focused reproductions

- A temporary copy of the maintained backend launcher used disposable PostgreSQL and Redis and stopped after bootstrap, grants and a restricted-role probe. The exact context test passed. The restricted role could read users and could neither delete users nor create objects in public. The local run does not establish hosted root cause or satisfy the final 33-suite, 204-case inventory.
- A reduced Compose model on native ARM64 used only the committed TLS init service and exact pinned Prometheus image, using both original private network attachments, the generated certificate volume, disposable token files and the named storage volume. The daemon started the container. The vendor process could read the Prometheus config, both certificate files and both credential files, and write storage. The readiness endpoint returned ready. This did not run the full deployment, connect to application scrape targets or reproduce the hosted AMD64 error.
- Promtool accepted the scrape configuration and all 43 queries. Compose and Grafana provisioning contract validation, 48 Python fixtures, shell syntax, actionlint and whitespace checks passed. The mandatory Java inventory remains 33 suites and 204 cases. Pinned Trivy 0.76.2 found no checkout credentials.

## Diagnostic corrections

The Maven failure path now records the actual exit status, launcher deadline behavior, last successful checks and a classification of bounded head and tail output. Monitoring failures preserve command category, status, timeout classification and the matching Compose output category. Before cleanup, the verifier requests only status, exit code, OOM, health and runtime error from Docker. The artifact retains enum-like values and allowlisted error classifications, without retaining raw Docker messages, environment data or credential-bearing command arguments. Missing inspection is reported separately. The original failure still fails the run and cleanup still runs. Mandatory fixtures reject synthetic credential canaries in private error text.

Both underlying defects remain unresolved. No startup behavior, image versions, role privileges, deadlines, secret permissions, network restrictions or acceptance requirements changed.

## Release and reliability

The existing hosted seven-target scan remains the release reference. It completed with 162 blocking records and zero exceptions. PostgreSQL reported 130, Redis seven, Prometheus six, Grafana ten, and each application image three. The nine application-image records identify one advisory, CVE-2026-136270, across three Ubuntu packages in each image. The [monitoring report](feature-19-6-monitoring-verification.md#hosted-outcome) retains the exact AMD64 identities and severity breakdown. No upgrades or policy changes are part of this candidate.

The gateway timeout, Compose startup deadline, HTTP read deadline, local PostgreSQL bootstrap connectivity failure and intermittent Docker build failure remain open. Hosted Flyway bootstrap and monitoring startup are tracked separately. The earlier registration timeout remains unexplained. Successful focused tests establish local behavior and diagnostic value, while live expiry and full deployment acceptance remain incomplete.

## Exact proposed candidate and hosted verification

The following commands are proposed for explicit approval. They have not been executed.

```bash
git add -- \
  .github/workflows/ci.yml \
  finwallet-api/docs/feature-19-5-distributed-tracing-verification.md \
  finwallet-api/docs/feature-19-6-monitoring-verification.md \
  finwallet-api/docs/feature-19-6a-startup-failure-investigation.md \
  finwallet-api/docs/feature-19-observability-plan.md \
  finwallet-api/scripts/ci/backend.sh \
  finwallet-api/scripts/ci/deployment_smoke.py \
  finwallet-api/scripts/ci/failure_diagnostics.py \
  finwallet-api/scripts/ci/failure_diagnostics_test.py
git diff --cached --check
git commit -m 'fix: retain sanitized bootstrap and monitoring startup diagnostics'
git push origin feature/19-observability
```

The push should trigger one pull-request synchronization run on [draft PR #2](https://github.com/haujin-25/finwallet/pull/2). Match the hosted checkout tree to the candidate and require complete backend and frontend regressions, all seven image scans, and every existing deployment gate, including monitoring readiness, authenticated queries and isolation, dashboard provisioning, expiry and signed settlement, browser coverage, restart and fresh zero-discrepancy authoritative reconciliation. The aggregate release gate must still reject policy blockers. Failed stages must retain bounded evidence and clean up.

## Authorized hosted reverification

[Run 49149233712, attempt 1](https://github.com/haujin-25/finwallet/actions/runs/49149233712) ran on GitHub-hosted Ubuntu 24.04 Linux AMD64 for commit `518d489c5cb4afc16346052682f34a8282ef30c1` on [draft PR #2](https://github.com/haujin-25/finwallet/pull/2). The synthetic merge checkout had the same tree as the candidate, `3e92186e005201f2a4f0266d9f9a06b63a9bbccc`. The approved nine paths above were the exact commit inventory. Pre-push checks passed 48 Python fixtures, Python and shell syntax, actionlint and whitespace validation. Trivy 0.76.2 found zero credentials across 534 checkout paths and in the downloaded sanitized artifacts. The focused local results were reused.

| Mandatory job | Duration | Result |
| --- | ---: | --- |
| Backend regression | 25s | Failed during Flyway bootstrap. Full Maven and the final 33-suite, 204-case inventory were not reached. |
| Frontend regression | 47s | Passed 158 tests across 17 files, 147 mandatory cases across 15 files, frozen installation, lint, types, build and compiled-runtime verification. |
| Dependency and secret verification | 23s | Passed all five scan targets, with zero findings. |
| Docker build verification | 1m 35s | All three builds and AMD64, Java 21.0.13.1 and UID:GID 10001:10001 inspections passed. All seven image scans completed. The policy rejected 164 blocking records. |
| Deployment topology verification | 1m 16s | Failed at Compose config and image rebuild. Disposable cleanup passed. |
| Required verification | 2s | Failed on backend bootstrap, deployment and completed image policy rejection. |

PostgreSQL, Redis, role creation and fixture login passed. The recurring Maven Spring context bootstrap exited 1. The new retained classification was unclassified and the launcher imposed no deadline. The evidence does not establish the Maven failure cause.

The deployment job reported CalledProcessError at the combined Compose configuration and image rebuild stage. The artifact does not identify the specific failing command, numeric exit or underlying cause. This failure precedes the former monitoring startup stage and does not establish a recurrence of the intermittent Docker build finding. The new monitoring startup diagnostics were not exercised. No deployment application startup, migrations, restricted-role or TLS smoke, registration, financial independence, monitoring acquisition/startup/readiness, authenticated scrapes, isolation checks, dashboard provisioning or queries, monitoring persistence, live traces or expiry, financial regression, browser scenarios, restart reconstruction or authoritative reconciliation was reached. No screenshots were captured. Cleanup confirmed removal of the disposable Compose containers, volumes and networks.

Trivy 0.76.2 recorded a vulnerability database update of 2026-12-13 13:00:50 UTC and Java database update of 2026-12-13 00:59:35 UTC. These are complete AMD64 results, with zero active exceptions.

| Target | Image ID | Critical | High | Medium | Low | Unknown |
| --- | --- | ---: | ---: | ---: | ---: |
| backend | `sha256:6a175eb3061bc3f5484f4656ddf4d4164c40e8180441c7cadd68e9a2eaa1ac15` | 0 | 3 | 165 | 29 | 0 |
| gateway | `sha256:8162a09777e7716cfe7c5d2eddeaffcb05a07e28c51bc8e6c586d7ef18e79d23` | 0 | 3 | 165 | 29 | 0 |
| migrator | `sha256:c422e2d0fdb2fd6afefea97146bf4d041ae4d3fede741e70d1be154152004e8f` | 0 | 3 | 167 | 29 | 0 |
| postgres | `sha256:52038f9623b193c40244a62b097ce6e229719fcbfa575fe930e358eecac7f1ff` | 4 | 126 | 275 | 215 | 31 |
| redis | `sha256:bb8953020f6597e47d5d699a9910a25d77a69608dbd58e0f722940598ed85fc0` | 0 | 7 | 11 | 10 | 0 |
| prometheus | `sha256:1ba6092485e679637f4d2fb8f2e0d83706bec6b139908a1f9910d9b424e80941` | 0 | 8 | 7 | 0 | 16 |
| grafana | `sha256:f1dd65ff10c3663ebbc4e0b72ef1206f1d114028093a8a08546638901d0a4464` | 0 | 10 | 26 | 10 | 113 |

The nine application-image records still represent CVE-2026-136270 across libc-bin, libc6 and locales in each image. Prometheus increased from six to eight blocking records. All earlier reliability findings remain open. Neither historical startup cause was established, and the earlier registration timeout remains unexplained.

**Disposition.** Feature 19.5 full tracing acceptance incomplete. Feature 19.6 hosted verification and deployment acceptance incomplete. Application not ready for release. Feature 19.7 not ready. The results remain local documentation edits after the single approved commit, push and run.

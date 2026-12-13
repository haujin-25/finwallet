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

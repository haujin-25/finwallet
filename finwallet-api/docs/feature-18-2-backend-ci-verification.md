# Feature 18.2 — Backend CI verification

[FinWallet CI](../../.github/workflows/ci.yml) runs on pushes to `main`, pull requests targeting `main` and manual dispatch. The `Backend regression` job provisions disposable PostgreSQL and Redis on Ubuntu 24.04. The `Required verification` job evaluates the backend result even when the job fails or is skipped, and only accepts `success`. The workflow has no path filters. Superseded runs for the same pull request can be cancelled. Pushes and manually dispatched runs use separate concurrency groups.

## Execution

1. Checkout without persisted credentials and install Temurin Java 21.0.13 through commit-pinned actions. Cache Maven dependencies keyed by the POM and wrapper settings. The script-only Maven Wrapper pins Maven 3.10.1 and verifies the SHA-256 of a fresh distribution download.
2. Run the report verifier's fixture tests. Connect through dynamically published service ports using PostgreSQL 15 and Redis 7.4. GitHub service health checks are bounded. The runner's PostgreSQL client connects to the PostgreSQL 15 service. [Ubuntu 24.04 runner inventory](https://github.com/actions/runner-images/blob/main/images/ubuntu/Ubuntu2404-Readme.md) The script independently checks the actual client connections before starting Maven.
3. Bootstrap one disposable `finwallet_ci` database. The CI-only PostgreSQL bootstrap identity creates a non-superuser fixture owner and a separate restricted runtime login. The fixture owner can assume the runtime role for tests. The runtime role has no memberships or schema ownership. Use the existing Flyway context test to migrate the empty database, then apply [the existing runtime grant script](../scripts/grant-runtime-privileges.sql) as the fixture owner.
4. Run `./mvnw -B -ntp clean test` with the disposable datasource, real Redis on loopback, and both `FINWALLET_TEST_REDIS_PORT` and `FINWALLET_TEST_RUNTIME_ROLE` explicitly set. The script supplies a fresh Maven process environment. Maven uses the repository's Surefire configuration and normal discovery. There are no Maven submodules or Failsafe runs in the current POM. The gateway suite manages its own loopback server and provider schemas. Password recovery uses local GreenMail.
5. Parse the fresh Surefire XML and enforce the backend contract even when Maven returns success. Any Maven failure still fails the job. Retain the allowlisted `summary.txt` as an artifact for up to 14 days, including when a Maven or report step fails.

## Test report contract

[The policy](../scripts/ci/required-tests.json) names 185 mandatory methods in 24 suites. It covers authorization, refresh and recovery, Redis, restricted database privileges, wallet administration, transfer atomicity and overspending, idempotency, balanced journals, verified provider evidence, funding, withdrawals, refunds, reversals, monetary limits and reconciliation. It requires minimum passing invocations per method, including parameterized regressions. Any skipped, failed or errored case anywhere in the suite fails the gate. Missing, malformed, duplicate, empty and internally inconsistent report evidence also fails. Moving or intentionally removing a mandatory case requires reviewing the policy alongside its replacement coverage. Adding tests does not require updating a repository-wide count. The policy covers critical methods and leaves Maven to discover optional unit tests. Changes to report layout, suite names or parameterized naming must update the verifier with matching fixtures.

The single full Maven invocation starts with `clean`, which removes the bootstrap test reports and stale outputs. CI does not cache reports. The verifier deliberately accepts only the current single-module Surefire format. If Failsafe or modules are introduced, extend this contract explicitly as part of that change.

## Diagnostics and security

The artifact records the failed stage, status and allowlisted report evidence. Raw XML, test console output and process environments stay out of the artifact because Maven reports can contain system properties, fixture credentials and HTTP diagnostics. A service failure before checkout is visible in GitHub's service initialization logs. Local developers can opt into mode-restricted raw Maven logs with `CI_KEEP_LOCAL_LOGS=1`. Treat those as sensitive and inspect them locally. The job uses no repository credentials beyond read-only checkout access and has no deployment or publishing step. The only fixed database password is the disposable service bootstrap password, which must never be reused outside CI.

## Local reproduction

Run from a disposable checkout of `finwallet-api`. Maven clean removes that checkout's `target` directory, including any exported certificate stored there. Install Java 21, Python 3, Bash and PostgreSQL 15 client tools. Start **new** PostgreSQL and Redis containers with unused loopback ports, using unique names if running more than one copy.

```sh
export CI_POSTGRES_PASSWORD=disposable-ci-bootstrap
docker run --rm -d --name fw-ci-pg -p 127.0.0.1::5432 \
  -e POSTGRES_DB=finwallet_ci -e POSTGRES_USER=finwallet_ci_bootstrap \
  -e POSTGRES_PASSWORD postgres:15-bookworm
docker run --rm -d --name fw-ci-redis -p 127.0.0.1::6379 redis:7.4-alpine
docker exec fw-ci-pg pg_isready -h 127.0.0.1 -U finwallet_ci_bootstrap -d finwallet_ci
docker exec fw-ci-redis redis-cli ping
export CI_POSTGRES_PORT=$(docker port fw-ci-pg 5432/tcp | awk -F: '{print $NF}')
export CI_REDIS_PORT=$(docker port fw-ci-redis 6379/tcp | awk -F: '{print $NF}')
export CI_DIAGNOSTICS_DIR=$(mktemp -d)
python3 -m unittest discover -s scripts/ci -p 'test_*.py'
bash scripts/ci/backend.sh
python3 scripts/ci/verify_reports.py target/surefire-reports
docker stop fw-ci-redis fw-ci-pg
```

If a readiness probe fails, wait for successful health checks before running the script. Create fresh containers before repeating a failed run that already created roles. Never use a developer, shared or production database. `CI_MAVEN_REPOSITORY` optionally selects a writable local dependency cache for reproduction.

## Verification

| Check | Local result |
| --- | --- |
| `actionlint .github/workflows/ci.yml` | Passed with actionlint 1.7.7. |
| `bash -n scripts/ci/backend.sh` and `sh -n mvnw` | Passed. Both scripts are executable. |
| `MAVEN_USER_HOME=<fresh-temp-directory> ./mvnw --version` | Download and checksum verification passed for Maven 3.10.1 on Temurin 21.0.13. |
| `python3 -m unittest discover -s scripts/ci -p 'test_*.py'` | 13 passed. Includes growth, empty and invalid reports, omissions, failures, errors, skips and duplicate cases. |
| `bash scripts/ci/backend.sh` | Passed in a clean temporary checkout with disposable PostgreSQL and Redis and an explicit local Maven dependency cache. The bootstrap test passed and the full `clean test` ran **348 tests with 348 passed, zero failures, errors or skips**. Maven time was 2 min 10 sec. |
| Targeted evidence in the same Maven run | 19 gateway, 8 Redis rate-limit, 7 password recovery including 2 Redis-enabled methods, 2 restricted runtime role and 4 transfer concurrency cases passed. |
| `python3 scripts/ci/verify_reports.py target/surefire-reports` | Accepted fresh XML evidence for all 24 mandatory suites. Rejected a copy with the runtime privilege report omitted and a copy with an actual required case marked skipped. |
| Disposable infrastructure negative checks | A refused PostgreSQL connection and a refused Redis connection each returned nonzero at the respective readiness stage, before Maven. |
| `git diff --check` | Passed. |

The first local bootstrap exposed a schema ownership issue with the non-inheriting fixture role. Explicitly assigning the disposable `public` schema to the fixture owner resolved it while leaving the runtime grants unchanged. The successful run used macOS with Docker Linux database services. A GitHub-hosted Ubuntu run remains pending.

## GitHub setup and rollback

After an authorized push, confirm the workflow on a real pull request and confirm that a backend failure blocks `Required verification`. Configure branch protection to require that job from GitHub Actions only after validating the displayed check name. Add the `merge_group` trigger before enabling a merge queue. Branch protection and repository settings are outside this change. If rolling back, coordinate removal or replacement of the required check before reverting the workflow so merges are not left waiting for a removed job. The application code, privilege script and migrations have their existing behavior. Frontend, Docker build and Compose smoke jobs remain in later phases.

The ordinary Maven suite uses the fixture owner for fault injection. The privilege tests explicitly switch to the restricted runtime role. Verifying the deployed backend and gateway processes under their restricted roles belongs to the Compose lane. The service tags track the repository's existing PostgreSQL 15 and Redis 7.4 image families. Digest pinning remains a later reproducibility task.

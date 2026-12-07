# Feature 18.5 — Docker build verification

[FinWallet CI](../../.github/workflows/ci.yml) adds an independent **Docker build verification** job on Ubuntu 24.04. It runs alongside the existing Maven and frontend jobs on separate hosted runners. This avoids putting the image build on the regression jobs' critical path and keeps build resource contention off those runners. **Required verification** accepts success only from all three jobs. The new job uses the runner's Docker Buildx, loads each image into the runner's daemon and uses no registry login or publishing step.

## Supported images

[The API Dockerfile](../Dockerfile) and `finwallet-api/` context produce three unique application images. Both Compose migration services use the same migrator target and supply different arguments. Redis, PostgreSQL, Mailpit and the TLS initialization container use upstream infrastructure images. The frontend remains the supported Bun-built **Node BFF artifact**. There is no frontend Dockerfile or Compose frontend service. Containerizing it would add a deployment contract outside this phase. Its frozen install, Node entry point, HTTPS-only upstream, mock-mode restrictions and session isolation remain covered by the [frontend regression job](feature-18-3-frontend-ci-verification.md).

| Target | Runtime and entry point | Runtime configuration and dependencies |
| --- | --- | --- |
| `backend` | Temurin 21 JRE on Jammy, `java -jar /app/finwallet.jar`. Compose binds container TCP 8080 to loopback on the host and configures its HTTPS readiness route. | PostgreSQL, Redis, JVM trust and TLS mounts. Runtime settings include datasource credentials, JWT secret, provider authentication, and optional SMTP. In Compose it depends on gateway and successful migration. |
| `gateway` | Same JRE and JAR, existing Spring Boot PropertiesLauncher with `finwallet_gateway.GatewayApplication`. Compose uses HTTPS 8090 on the internal network and configures its HTTP readiness path over TLS. | Its own PostgreSQL database, runtime TLS mounts, callback URL, and separate simulator API and webhook credentials. The packaged gateway fails at the entry point when its API secret is absent. |
| `migrator` | Same JRE and JAR, `/bin/sh /app/migrate.sh` with backend or gateway argument from Compose. Includes `psql`, both grant scripts and no listener. | One-shot PostgreSQL migration identity, matching datasource and runtime role name. This image packages Flyway histories and grant files. Docker build verification does not exercise deployed role grants or execute a migration against Compose. |

All three image configurations use `10001:10001`, work from `/app`, and declare no image volumes, ports or health-check instructions. Compose supplies ports, mounts, health checks and job ordering. The app directory is read-only to the runtime identity. Offline probes also run with a read-only root, no added capabilities and no network. Full JVM applications may need ordinary writable temporary storage such as `/tmp`, which is available in the existing Compose filesystem. Full three-service operation with a read-only root was not tested.

## Build inputs and repeatability

The build stage uses Temurin 21 JDK on Jammy and the Maven 3.10.1 Wrapper. It downloads dependencies into the image build stage and packages the application. The Wrapper verifies the Maven ZIP checksum. No local Maven cache or developer Maven settings are copied. Image packaging skips tests because a separate mandatory Maven regression job runs them with disposable services. The runtime targets copy just the JAR plus the migrator scripts where applicable. Curl is available for Compose health probes. Maven and the Java compiler are absent from final stages.

The JDK and JRE are pinned to Docker Hub's multi-platform index digests, preserving both Linux AMD64 and ARM64 manifests. CI targets **Linux AMD64**. Use the latest reviewed Java 21 security release when updating both digests and repeat this gate before merging. Apt packages, transitive registry contents and build timestamps are not fully pinned and no byte-identical build claim is made. BuildKit reuses common compile/runtime layers within the job. There is no cross-job image cache and builds still require accessible upstream registries.

The allowlist copies only the named Maven Wrapper properties file, the source needed to package the JAR, and the named migration/grant scripts. A synthetic `.mvn/settings.xml` reached the initial filtered context probe despite the attempted directory allowlist. Explicit directory exclusions and the single-file Dockerfile copy close that gap. Synthetic environment files, keys, Git metadata, test files, stale outputs, a SQL dump, logs and dependency directories are also checked before application image builds. No Docker secret build arguments are supplied. The job inspects configured environment **names**, selected packaged resources and known canaries. This is scoped verification rather than an exhaustive secret or vulnerability scan.

## Reproduction and diagnostics

Run from a clean working tree or a temporary checkout with Docker Buildx and Compose available.

```sh
CI_DIAGNOSTICS_DIR="$(mktemp -d)" \
  python3 finwallet-api/scripts/ci/container_images.py --platform linux/amd64
```

Use `--platform linux/arm64` for native ARM64 verification. The Python entry point runs `docker compose --env-file <synthetic-file> config --quiet` against the base Compose file, standalone Redis, standalone Mailpit, and base-plus-Mailpit. It checks the base model's target and role handoff without emitting expanded configuration. It exports an allowlist probe with `docker buildx build --file - --output type=local,dest=<scratch>`, then runs `docker buildx build --platform <platform> --target <target> --load --tag <unique-tag> <staged-context>` for backend, gateway and migrator. The script checks local image metadata, runtime Java, the app directory and the packaged Boot entry points and migration resources. The migrator also checks its shell syntax, PostgreSQL client availability and rejection of an unsupported target. The script releases its temporary image tags and directory. It never brings up a Compose project or touches development data.

The job uploads only its allowlisted summary for 14 days, including the failed stage where applicable. Expanded Compose configuration, image inspection JSON, raw logs and images stay out of the artifact. To keep raw logs from a failed Docker command privately on a local machine, set `CI_KEEP_LOCAL_LOGS=1`. Keep those logs out of source control and shared artifacts.

## Verification

The cold build started with empty container dependency layers for the pinned JDK. The final gate also passed from an isolated Git archive of the backend with the approved Feature 18.5 files overlaid. Docker Desktop on macOS ARM64 built and ran **Linux AMD64 under emulation**. The pinned manifests advertise both Linux AMD64 and ARM64. A native AMD64 runner and a full ARM64 application build were not exercised in this phase.

| Target | Build and image verification | Docker-reported size |
| --- | --- | ---: |
| Backend | Passed. Temurin 21.0.13.1, `10001:10001`, expected Boot launcher, packaged app and both migration histories. | 363,153,922 bytes |
| Gateway | Passed. Same runtime and identity, gateway entry point rejected missing simulator authentication before any service connection. | 363,153,922 bytes |
| Migrator | Passed. Same runtime and identity, packaged grant files and `psql`, valid shell syntax, invalid migration target rejected. | 422,984,429 bytes |

| Command or check | Result |
| --- | --- |
| `CI_DIAGNOSTICS_DIR=<dir> python3 finwallet-api/scripts/ci/container_images.py --platform linux/amd64` | Passed. Includes three `docker buildx build --platform linux/amd64 --target <target> --load --tag <tag> <context>` invocations, `docker image inspect` and offline read-only container probes. |
| `docker compose --env-file <synthetic-file> config --quiet` | Base, Redis, Mailpit and base-plus-Mailpit passed. The backend and gateway retain separate one-shot migration handoffs. |
| Filtered context export | All synthetic exclusions passed after correcting the initial Maven settings leak. Both Boot history directories remained packaged. |
| Negative build and inspection | The initial clean backend build failed Wrapper checksum verification as designed. The fixed build passed. A unique nonexistent required image returned an inspection failure. |
| Local aggregate shell simulation | Accepted three successes and rejected failure, skip, cancellation and missing on each dependency. The GitHub-hosted failure drill remains pending. |
| `bash finwallet-api/scripts/ci/local-backend.sh` | 350 passed, zero failures, errors or skips. All 25 mandatory suites verified, including 19 gateway cases. |
| `python3 scripts/ci/runtime.py` in the existing isolated frontend build | Passed. Valid HTTPS configuration returned 200. Invalid or missing upstream, mock flags and a runtime downgrade returned correlated 500 responses. The frontend source, dependencies and runtime target were unchanged, so the full 155-case frontend result remains Feature 18.4 evidence. |
| `actionlint .github/workflows/ci.yml`, Python compilation and `git diff --check` | Passed. |

## Findings

| Severity | Evidence and impact | Status |
| --- | --- | --- |
| High | The first clean image build lacked `unzip`. The Wrapper switched to the tarball and rejected it against the pinned ZIP checksum, blocking the packaged targets. | Added `unzip` in the build stage only. Checksum verification remains mandatory. |
| High | A synthetic local Maven settings file entered the build context under directory matching. Maven settings may hold registry credentials. No actual credential was found by this probe. | The Dockerfile copies one Wrapper file and the ignore rules explicitly deny other `.mvn` inputs. Synthetic exclusions are tested before packaging. |
| Medium | Mutable Temurin tags made the JDK and JRE vulnerable to build drift. Apt and Maven network inputs can still change or become unavailable. | Both base indexes are pinned. Refresh the pins together on reviewed Java security updates. Dependency provenance and comprehensive scanning remain later work. |
| Medium | The existing gateway timeout is intermittent in local verification and has no proven cause. | Open. The gateway feature, tests, timeouts and failure handling retain their existing behavior. |

## Outstanding work and rollback

Hosted execution, the required-check failure drill and branch protection remain pending. Actual startup against PostgreSQL and Redis, deployed restricted-role separation, internal HTTPS, the complete Compose smoke test and browser E2E remain for topology verification. The intermittent gateway HTTP timeout from Feature 18.4 remains open. This phase adds no retry or timeout increase. Vulnerability scanning, wider credential auditing and supply-chain policy remain later work.

If reverting the job, remove its dependency and result check from the aggregate together. Preserve the established aggregate name and both application gates. If changing the Docker base pins, retain a compatible archive tool for the Maven checksum and validate a cold build before relying on the replacement.

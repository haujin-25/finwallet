# Feature 18.7 — Security and CI verification

**Verdict: NOT READY.** The CI gates are implemented and the isolated application checks were exercised. Unresolved High and Critical advisories prevent successful Required verification. GitHub-hosted execution, the required-check failure drill and branch protection still require approval and verification.

## Assessment scope

| Surface | Assessed evidence and boundary |
| --- | --- |
| Spring API, simulator and migrator | Resolved Maven project dependencies split into runtime and test-only inventories. Their three deployment images contain the shared Spring JAR. Scan reports retain packaged JAR and OS inventory counts. Application image checks verify non-root UID/GID 10001:10001, entrypoints, migrations, runtime versions and filtered build contexts. |
| Node BFF and browser frontend | Bun lockfile resolves runtime and development dependencies. The production artifact runs on Node. Vite and test tooling can be development-only while still executing during untrusted builds. A lockfile scope does not prove a package is reachable in the deployed bundle. |
| Playwright | Separate locked test project, version 1.65.2. Both resolved npm packages were inventoried. Firefox is installed by the pinned Playwright CLI. The browser binary and hosted runner OS are outside this advisory inventory. |
| PostgreSQL and Redis | The scanner uses the service references in validated Compose configuration, also used by backend CI. Linux ARM64 digests were recorded locally. The workflow scans Linux AMD64. Mailpit is optional and absent from the mandatory topology. |
| Secrets and artifacts | Trivy inspects tracked and visible unignored regular files in this checkout, including environment templates, source, workflows, build contexts and docs. It excludes ignored local files, symlinks and Git history. Raw reports live in private temporary storage. Only file path, line and rule are retained for a secret finding. |
| Application controls | Existing mandatory evidence covers authentication and authorization, refresh rotation and revocation, recovery, Redis limits, secure cookies, frontend upstream/mode policy, TLS, provider verification, deployed role restrictions, protected history, exact money and idempotent settlement. The deployment rerun exercised these boundaries with synthetic users over the real BFF and gateway. |

This is an advisory and configuration assessment. It does not establish exploitability, cover all statically bundled binaries or certify production security. In particular, the image scan does not replace vendor advisories for Temurin, PostgreSQL and Redis upstream binaries. The Node runtime was reviewed against [Node.js November security releases](https://nodejs.org/en/blog/vulnerability/november-2026-security-releases/).

## Scanner and evidence

[Trivy 0.76.2](https://github.com/aquasecurity/trivy/releases/tag/v0.76.2) covers Bun lockfiles, CycloneDX inventories, container images and secret patterns with one pinned binary. The installer verifies the specific Linux AMD64 or macOS ARM64 archive SHA-256. Trivy scans Maven Dependency Plugin 3.10.0's resolved tree via temporary CycloneDX files. Maven runtime scope includes compile and runtime resolution, and test-only package identities are excluded from the runtime inventory. Bun findings preserve Trivy's package-level development scope. OWASP Dependency-Check would add a second advisory service without covering Bun or image and secret requirements. OSV-Scanner would need separate image OS and secret tools. The temporary CycloneDX inventory makes the Maven scan reproducible without adding an SBOM registry or claiming signed provenance.

The vulnerability DB was updated Dec 6, 2026 at 01:12 UTC and due Dec 7 at 01:12 UTC. The Java DB was updated Dec 6 at 00:58 UTC and due Dec 9 at 00:58 UTC. The scanner checks DB schemas and both the last update and next update. Maximum ages are 36 hours for the vulnerability DB and 72 hours for the Java DB. The Java DB is required for image scans. Missing or expired data, failed commands, wrong artifacts, wrong platforms, stale timestamps, malformed reports or empty analyzer inventories fail. Freshness checks do not attest to upstream advisory completeness. Each invocation starts with a private report directory and clears any old sanitized report at its designated output path.

Evidence records the checkout revision and whether the working tree has changes. Reports contain package identifiers, installed and fixed versions, severity and source, scope, disposition, digest/platform and timing. No raw scanner result or full filesystem inventory is uploaded. Image package/advisory counts include multiple affected binary packages for a single CVE. They are not unique CVE counts.

## Assessment results

| Component and scope | Critical | High | Medium | Low | Unknown | Inventory |
| --- | ---: | ---: | ---: | ---: | ---: | --- |
| Maven runtime | 0 | 0 | 0 | 0 | 0 | 119 packages |
| Maven test-only | 0 | 0 | 0 | 0 | 0 | 42 packages |
| Frontend runtime graph | 0 | 3 | 2 | 0 | 0 | 600 packages across both frontend scopes |
| Frontend development | 2 | 10 | 8 | 1 | 0 | Same Bun lockfile |
| Browser test-only lockfile | 0 | 0 | 0 | 0 | 0 | 2 packages |
| Backend image | 0 | 0 | 127 | 28 | 0 | 143 OS packages, 115 JARs |
| Gateway image | 0 | 0 | 127 | 28 | 0 | 143 OS packages, 115 JARs |
| Migrator image | 0 | 0 | 123 | 28 | 0 | 153 OS packages, 115 JARs |
| PostgreSQL image | 4 | 123 | 258 | 215 | 22 | 155 OS packages plus 4 Go binaries |
| Redis image | 0 | 7 | 11 | 10 | 0 | 20 OS packages |

The source scan completed with zero credential findings across 478 files. A separately generated disposable private-key canary was detected, caused the policy to fail and did not appear in the sanitized evidence. Git-history secret scanning was not performed. No false positives have been formally confirmed and no exceptions are approved.

| Finding | Evidence, exposure and disposition |
| --- | --- |
| **SEC-01 High, frontend runtime** | `js-yaml` 4.3.0 is flagged by CVE-2026-84375 and GHSA-5p4m-2wfm-xmqj. `source-map-js` 1.2.1 is flagged by CVE-2026-93749. The lockfile classifies these as runtime. Reachability in FinWallet and advisory overlap remain unconfirmed. Review graph owners and test narrow updates to 4.3.2 and 1.2.2 respectively. Registry availability was verified. The two Medium Seroval issues also have an available 1.6.11 candidate. |
| **SEC-02 Critical/High, frontend development** | `cross-spawn` and `shell-quote` have Critical findings. Further High findings involve `brace-expansion`, `cross-spawn`, `launch-editor`, `nanoid`, `vite` and `ws`. Build, test and dev use warrants review even though this is not proof of production exposure. Review the owning dependency chains together, assess compatible fixes and rerun frozen install, runtime and browser smoke. |
| **SEC-03 Critical/High, PostgreSQL runtime** | Debian/Go findings include Critical CVE-2025-7458 (`libsqlite3-0`), CVE-2026-6653 (`libxml2`), CVE-2023-45853 (`zlib1g`) and CVE-2025-68121 (Go `stdlib`). Thirty-three Critical/High package findings have a fixed version listed. Network isolation limits direct exposure without removing the image findings. Compare a patched official PostgreSQL 15 digest and vendor disposition for the remainder. Do not change distro/privileges or assume unused build utility code is harmless without evidence. |
| **SEC-04 High, Redis runtime** | Alpine flags CVE-2026-140044 across BusyBox packages and CVE-2026-107494 / CVE-2026-124709 across OpenSSL libraries. Fixed versions appear for all seven affected package records. Evaluate a patched Redis 7.4 digest with exact package evidence, then rerun Redis rate-limit and Compose checks. |
| **SEC-05 High, Node CI runtime pin, remediated** | CI used Node 22.16.0 before the November security patches. Both frontend CI jobs now use Node 22.23.5. The native Node archive checksum, 155 frontend tests, release policy and real browser deployment were verified. The project runtime compatibility floor is unchanged. |
| **SEC-06 Medium, supply-chain residuals** | The Maven Wrapper ZIP checksum, frozen Bun locks, immutable action SHAs and exact application base digests are in place. The PostgreSQL and Redis tags float and the local and hosted platforms can resolve different manifests. Review compatible digest updates alongside SEC-03/04. Browser/runner artifacts, Maven's broader plugin graph, base-image signature verification, and build provenance are outside current automated coverage. |

Application image hashes, service-image platform digests and all package/advisory dispositions are retained in the sanitized reports. The runtime base for all three application images is `eclipse-temurin:21-jre-jammy` pinned to the application base digest in [Dockerfile](../Dockerfile). The build-stage Temurin JDK digest is pinned separately. All three locally verified images used Java 21.0.13.1. The standalone container builds measured 353,897,164 bytes for backend and gateway each and 412,858,602 bytes for migrator. Direct reachability or exploitation was not tested.

## Policy and workflow

`Dependency and secret verification` runs independently with the pinned Java setup and verifies Maven, both Bun lockfiles and the checkout. `Docker build verification` uses the same job-local image tags for metadata and vulnerability assessment, before removing those tags. It also scans the resolved PostgreSQL and Redis image references. It does not publish images. Deployment and Docker builds run independently on GitHub-hosted runners from the same revision, keeping full deployment diagnostics available when a security finding blocks the build gate. Test and scan artifacts do not cross jobs. The image scans and dependency scans each reuse their DB within their own job. No stale or cross-job scanner DB cache was introduced.

`Required verification` always evaluates Backend regression, Frontend regression, Docker build verification, Deployment topology verification, and Dependency and secret verification. All five must be successful. The workflow uses only read-only contents permissions, SHA-pinned actions, and a checkout without persisted Git credentials. PRs run on the ordinary pull-request event. The current workflow does not interpolate PR-supplied strings into the shell. Build caches can accelerate reruns but cannot satisfy missing evidence. Required workflows, scanner code and exception files should receive protected review because a contributor could propose changes to the gate itself.

Any High or Critical package finding blocks across runtime and development. Checkout secret findings and image OS end-of-life flags block. Lower severity findings stay visible for triage alongside sources and fixed versions. No blanket exclusions or fix-availability filters are used. An exception must match the exact target, scope, advisory ID, package and installed version. It needs the accountable owner, evidence and rationale, approval reference and expiry. The gate rejects expired, duplicate or more-than-90-day records. An owner should record vendor analysis, reachability evidence, compensating controls and a review date before approving a disputed or unfixable item. The repository exception list is empty.

The five jobs upload only reviewed summaries and the two sanitized scan reports for 14 days. Maven and Vitest raw reports, process logs, environment files, Trivy diagnostics, keys, browser traces and images are not uploaded. Local debugging of existing smoke checks can opt into private logs. Scanner reports are intended for repository triage and should not be treated as public advisories.

## Reliability and performance

| Finding | Evidence and status |
| --- | --- |
| **REL-01 Medium, Maven gateway fixture** | Feature 18.4 timed out during `seedDeposit → fund → send` in `ExternalGatewayIntegrationTest#contradictoryRefundEvidenceCannotUndoPosting`. The client had a two-second connect timeout and five-second request timeout. Spring listens on a random HTTP port. The gateway uses a test-owned loopback listener and per-case PostgreSQL schema, starts without its delivery thread and closes the client/server after each case. The recorded failure was in the request from the test to Spring. It does not locate a stalled provider, database or application operation. The current serial run passed all 19 gateway cases, including the original failing case. Native workload contention remains a hypothesis. Keep open and correlate the test timing with Spring request and PostgreSQL lock diagnostics on a hosted run. |
| **REL-02 Medium, Compose startup** | Feature 18.6 observed an emulated startup failure and a native run that exceeded the existing 180-second Compose readiness budget during Spring initialization. ARM/AMD mismatch in the earlier helper cache was confirmed and fixed in 18.6. It does not prove the cause of the other readiness deadlines. Native recheck here completed both migrations, healthy services and DB/TLS checks in 60.1 seconds. Keep open. Capture per-service health timestamps, JVM startup duration, architecture and runner load on a failing run. |
| **REL-03 Medium, HTTP reads after readiness** | Two previous native deployments hit the eight-second deadline. One was registration during the existing API smoke, with a Redis fallback warning. Another was in the representative API scenario after successful deposit settlement. Current native financial phases took 6.8 and 4.3 seconds and completed. Readiness does not rule out later Redis command delay, JVM pauses or wallet/database lock contention. Keep open. Collect safe operation category, elapsed time, Redis and PostgreSQL connection timing, and container load during the next failure. |

Timeouts are unchanged. The harness now prints elapsed time for timed-out operations and the successful API/browser stages without emitting references, credentials or financial request contents. No automatic test retries were added.

Earlier measurements include 1m56s for Maven and a 69.2-second local successful topology startup. The serial Maven run here took 1m22s, with 9.926 seconds in the gateway suite. These runs used different host conditions and are not a measured optimization. Feature 18.5 also observed slow cold emulated build stages. In this phase the cached dependency scans took roughly 2 seconds for package analyzers and roughly 2 seconds for current-tree secret scanning, excluding Maven resolution. The first image scan spent roughly 74 seconds across five analyzers. A subsequent warm run took about 27 seconds, including the two remote service scans. The cold vulnerability DB fetch took roughly 40 seconds locally. Browser scenario time was 20.6 seconds, excluding the reused browser installation. These are local observations without controlled before/after hosted benchmarks. Build and artifact transfer timings on GitHub remain unknown.

The two independent image builds avoid moving executable Docker archives across jobs. The deployment frontend build is a clean release build from the same revision. Reusing the regression artifact would require a selective export after the release policy test sequence and additional cross-job artifact trust. Preserve that separation and existing Maven/Bun cache behavior. Revisit scanner cache and artifact strategy only after a cold and warm hosted measurement.

## Local reproduction and verification

From the repository root in an isolated checkout with Java 21, Python 3, Docker, Bun 1.4.4 and Node 22.23.5:

```bash
tools_dir=$(mktemp -d)
bash finwallet-api/scripts/ci/install-trivy.sh "$tools_dir"
export PATH="$tools_dir:$PATH"
python3 -m unittest discover -s finwallet-api/scripts/ci -p security_scan_test.py
CI_DIAGNOSTICS_DIR="$(mktemp -d)" python3 finwallet-api/scripts/ci/security_scan.py
CI_DIAGNOSTICS_DIR="$(mktemp -d)" python3 finwallet-api/scripts/ci/container_images.py --platform linux/arm64 --security
actionlint
bash -n finwallet-api/scripts/ci/install-trivy.sh
git diff --check
```

Use `linux/amd64` on native AMD64. A disposable `CI_TRIVY_CACHE_DIR` can be set to reuse freshly downloaded databases for local diagnostics. A nonzero result with `complete: true` and `policy_passed: false` is a successful assessment that blocked release. An incomplete report or nonzero scanner command is an infrastructure or evidence failure.

- Repository scan completed and exited 1 with **15 blocking advisories**, zero confirmed credential findings.
- Native ARM64 image scan completed and exited 1 with **134 blocking package/advisory records**. Three application images built and passed image/Compose metadata verification before the vulnerability policy ran.
- Ten security fixtures passed. Coverage includes scanner exit failure, malformed or missing evidence, stale or duplicate evidence, empty analyzer, valid complete evidence, Critical finding, expired exception and a secret finding. A real scanner run over the temporary private-key fixture also caused rejection.
- The exact aggregate shell program passed when all five results were successful and failed in 20 combinations containing an individual failed, skipped, cancelled or absent result.
- `bash finwallet-frontend/scripts/ci/frontend.sh` in a clean staged checkout passed the frozen lock, zero-warning ESLint, TypeScript, **155/155 tests across 16 files**, 144 mandatory cases, release build, and compiled runtime checks. Invalid upstream, production mock flag and unsupported truthy configuration were rejected.
- `python3 finwallet-api/scripts/ci/deployment_smoke.py --platform linux/arm64 --artifact <clean compiled server>` passed both PostgreSQL migrations and restricted identities, Redis, trusted HTTPS, provider authentication, verified deposits/refunds, transfer idempotency, three Playwright Firefox cases with zero retries and reconciliation with zero discrepancies. The project volumes, networks and containers were cleaned up.
- `bash scripts/ci/local-backend.sh` with Homebrew libpq first on PATH passed **350/350**, with zero failures, errors or skips and 25 mandatory suites. It included 19 gateway, 8 Redis, 7 password recovery, 2 restricted-role and 2 migration-upgrade cases. The first launcher invocation stopped at PostgreSQL bootstrap connectivity before Maven with the default client and cleaned up its disposable services. The alternate client invocation proved connectivity and ran the full suite. The first failure was not narrowed to client version versus host-port readiness.
- `actionlint`, Python syntax checks, `bash -n` and `git diff --check` passed. These are local results, without hosted or native Linux AMD64 evidence.

## Hosted execution and rollback

After authorization, first resolve or explicitly review the blocked advisories. From a temporary branch, run the main-targeted PR pipeline on the default Ubuntu 24.04 native AMD64 runner. Confirm all five mandatory jobs run, the aggregate fails closed, the scanner DB dates are current, and artifacts contain summaries only. Capture hosted timings for setup, browser download, each image build, service startup, smoke and DB download. No hosted-duration threshold has been inferred from the Mac results.

After the baseline is green, use an isolated test PR with a deliberate `exit 1` in a mandatory verification step. Confirm the direct and aggregate results are red. Check cancellation and superseded-run behavior, including that a failed or cancelled mandatory job cannot satisfy the gate. Remove the deliberate failure and confirm the new revision passes. Separately test an untrusted fork PR using read-only credentials and no production secrets. Only then, with approval, configure branch protection to require the stable Required verification check and reviewed changes to workflow/security-policy paths. No hosted run, remote settings change, workflow dispatch, commit, push or PR creation has been performed.

If the scanner integration must be reverted, revert its workflow invocation and new aggregate dependency together and retain the existing regression, build, deployment and browser gates. An emergency reversal is not evidence that an advisory was resolved. Maintain the advisory blockers in the release record. The Node security patch is independent of the scanning job and can remain pinned.

# Feature 18.8B — Final CI/CD review and handover

## Executive summary

Feature 18 delivers reproducible regression, image and disposable deployment verification. Three actual GitHub-hosted Linux AMD64 runs verified the pipeline, including explicit backend failure detection and recovery. Financial reconciliation was clean in all three. Required verification correctly rejected the infrastructure image policy in every run.

**Portfolio description.** FinWallet demonstrates a GitHub Actions pipeline for a simulated financial system. It verifies restricted database roles and migrations, preserves evidence for mandatory financial tests, builds and inspects images, scans dependencies and containers, and exercises a real HTTPS browser flow against disposable services. The hosted failure drill demonstrates enforcement without changing application logic. This project uses synthetic funds and a simulated gateway. It has no automated production deployment.

## Requirements traceability

“Complete” refers to the engineering objective of the phase. Security remediation and branch protection retain their separate dispositions.

| Phase | Objective and implementation | Local evidence | Hosted evidence and remaining limits | Status |
| --- | --- | --- | --- | --- |
| [18.1](feature-18-ci-cd-plan.md) | Audit repo and define phased mandatory gates and evidence contracts. | Java, Node, Bun, database/bootstrap and test inventories. | Implementation validated in later phases. | Complete |
| [18.2](feature-18-2-backend-ci-verification.md) | Backend regression in `scripts/ci/backend.sh`, Surefire verifier and policy. | Report fixtures and isolated PostgreSQL/Redis runs. | 350 tests and 25 suites in each run. Hosted artifact is a sanitized summary. | Complete |
| [18.3](feature-18-3-frontend-ci-verification.md) | Frozen install, static checks, Vitest and release BFF policy in frontend CI scripts. | Clean build, runtime canary and malformed/stale evidence fixtures. | 155 tests and 144 mandatory cases in each run. | Complete |
| [18.4](feature-18-4-integration-infrastructure-verification.md) | Disposable launcher, migrations, previous-version upgrades and split database privileges. | Both migration upgrade and runtime-role cases passed. | All required cases passed. Four reliability observations remain open. | Complete |
| [18.5](feature-18-5-docker-build-verification.md) | Build and inspect backend, gateway and migrator with `Dockerfile`, Compose and `container_images.py`. | Build contexts, synthetic exclusions, metadata and offline probes. | All builds passed. The later image security policy failed as expected. | Complete |
| [18.6](feature-18-6-deployment-smoke-verification.md) | Exercise trusted HTTPS, persistence and real browser flows through `deployment_smoke.py` and Playwright. | Native ARM64 smoke passed with zero discrepancies. | Three native AMD64 deployments passed. Production topology is outside the tested scope. | Complete |
| [18.7](feature-18-7-security-and-ci-verification.md) | Add Trivy, secret checking, exception validation and aggregate enforcement. | Ten scanner fixtures and 20 rejected aggregate simulations. | Complete repository and image evidence. Image blockers honored. | Complete |
| [18.7A](feature-18-7a-vulnerability-remediation.md) | Patch affected frontend dependencies and evaluate official service image variants. | All 15 frontend High/Critical records cleared, frozen lockfile and topology verified. | Repository scans passed. Service images still contribute 134 blockers. | Complete within scope |
| [18.7B](feature-18-7b-infrastructure-risk-assessment.md) | Assess exact images, reconcile package/advisory records and prepare inactive proposals. | 156 records reviewed, benign runtime probes and cross-platform artifact checks. | Same blocking set observed. No exception activated. | Assessment complete |
| [18.7C](feature-18-7c-final-remediation-assessment.md) | Check targeted libxml2 fixes and define the authorized hosted procedure. | Official image index matched, no supported compatible fix for both findings identified. | Hosted image evidence retained both findings. | Assessment complete |
| [18.8A](feature-18-8a-hosted-ci-verification.md) | Obtain native hosted evidence and exercise mandatory failure and recovery. | Snapshot, actionlint, artifact safety and byte-for-byte workflow comparisons. | All three authorized runs finished and produced evidence. No release approval. | Complete |
| 18.8B | Consolidate evidence, document reproduction and hand over repository state. | Read-only ref, checks and protection inspection, artifact revalidation, documentation and syntax checks. | Existing hosted evidence reused. No workflow rerun, publication or merge. | Complete |

## CI architecture

```text
Pull request targeting main | Push to main | Manual dispatch
                            |
                 Five parallel evidence jobs
   Backend | Frontend | Images | Deployment | Dependency + secrets
                            |
               Required verification (always)
                            |
               Success requires all five successes
```

Manual dispatch requires the workflow on the remote default branch. PR runs cancel superseded runs. Job dependencies let deployment produce evidence even when image scanning rejects the candidate. The aggregate uses `always()` and tests each result for exact success. It rejects any failed, cancelled, skipped or missing result. Only failure was exercised on the actual hosted run. Other outcomes were simulated locally. [Workflow](../../.github/workflows/ci.yml)

- **Backend.** Temurin Java 21.0.13 and the checked-in Maven 3.10.1 wrapper with a pinned archive checksum. Disposable PostgreSQL 15 and Redis 7.4 are provisioned before testing. Bootstrap, migration owner and runtime roles are distinct. Flyway and grants run before regression. Surefire evidence must include the required cases and rejects invalid counts, failures, skips and missing entries.
- **Frontend.** Node 22.23.5 and Bun 1.4.4 with a frozen lockfile. Lint and TypeScript must pass. Vitest reports must be complete and fresh. The compiled Node BFF is checked for HTTPS upstream policy, mock-mode rejection and server-only configuration isolation.
- **Images.** Buildx builds the backend, gateway and migrator for the selected platform. Inspection checks UID/GID, Java, image contents, Compose and runtime base. Trivy scans the three application images and two service images with verified integrity, freshness and coverage. The job distinguishes incomplete execution from complete policy rejection.
- **Deployment.** Disposable Compose starts the two PostgreSQL instances, Redis, migrators, gateway and backend. A separately compiled Node BFF and Playwright Firefox exercise the real HTTPS routes. The harness verifies trusted TLS, restricted database identity, financial posting and clean reconciliation. It removes disposable containers, volumes and networks on exit.
- **Dependency and secret verification.** Checksum-pinned Trivy scans resolved Maven runtime and test inventories, Bun frontend and browser lockfiles, and checkout files. The workflow uses read-only contents permissions, immutable action pins and no persisted checkout credentials. Hosted artifacts are sanitized summaries and structured reports retained for 14 days. Raw debug logs and browser traces are excluded.

Deployment verification exercises the tested topology. Release eligibility requires a passing security policy and separate authorization. Production deployment, image publishing and real payments are outside this pipeline.

## Hosted evidence and quality metrics

Ubuntu **24.04.5**, native **Linux AMD64**, in the GitHub Actions runner group. All times are recorded job elapsed seconds. Parallel wall time differs from summed runner time and billing.

| Job | Initial | Drill | Recovery |
| --- | --- | --- | --- |
| Backend regression | Pass, 104s | Intentional step failed, 128s | Pass, 109s |
| Frontend regression | Pass, 51s | Pass, 56s | Pass, 51s |
| Docker build verification | Policy rejection, 127s | Policy rejection, 94s | Policy rejection, 95s |
| Deployment topology verification | Pass, 164s | Pass, 175s | Pass, 168s |
| Dependency and secret verification | Pass, 26s | Pass, 23s | Pass, 28s |
| Required verification | Fail, 3s | Fail, 3s | Fail, 2s |
| **Parallel wall time** | **2m53s** | **3m04s** | **2m57s** |
| Summed job elapsed time | 7m55s | 7m59s | 7m33s |

| Run | Verification branch commit | Hosted result |
| --- | --- | --- |
| Initial | `cbf8fec12c634dfb40330a505c97390f4491a746` | [47745167898](https://github.com/haujin-25/finwallet/actions/runs/47745167898) |
| Drill | `7cf4bc67e4247e6022235179471ef2a04db0cb4c` | [47746197781](https://github.com/haujin-25/finwallet/actions/runs/47746197781) |
| Recovery | `416e1aae976ad2a7e012a75c8df2ad6ff84c3fa1` | [47747102143](https://github.com/haujin-25/finwallet/actions/runs/47747102143) |

Each run covered **350 backend test cases, 155 frontend test cases and three browser scenarios**. Repeated executions across three runs total **1,050 backend, 465 frontend and nine browser executions**. Backend coverage includes **25 mandatory suites, 187 required method entries and 273 minimum executions**. Frontend coverage requires **144 cases across 14 files**. The full Vitest suite has 16 files. There were zero failed, skipped or errored backend tests and zero failed, skipped or todo frontend tests. Browser scenarios used Playwright 1.65.2 and Firefox 159.0 revision 1572, with zero retries.

The drill's backend test step succeeded before a separate step printed `FINWALLET_18_8A_BACKEND_DRILL` and exited 1. The artifact upload succeeded. Required verification received both `BACKEND_RESULT=failure` and `CONTAINER_RESULT=failure`. Recovery removed only the injected step, restored the verified workflow byte for byte, and gave the aggregate a successful backend result. The image rejection kept the aggregate red throughout. Each run produced five diagnostic archives. Their allowed files and structured reports were reviewed, and the archive secret checks found no credentials. [Hosted evidence details](feature-18-8a-hosted-ci-verification.md)

Financial evidence includes restricted posting identities, DDL and immutable-history restrictions, funded deposit and refund, duplicate settlement protection, idempotent transfers, conflicting intent and insufficient-funds rejection, wallet isolation, secure browser sessions, logout revocation and persistence after restart. Reconciliation reported **zero discrepancies on all three runs**.

## Security and reliability handover

Trivy **0.76.2** used a vulnerability database updated **2026-12-07 01:06:13 UTC**, with next update on Dec 8 at 01:06 UTC. The image Java database was updated Dec 7 at 01:00:23 UTC. All three runs assessed the same 134 High/Critical blocking records across 67 unique IDs. Maven runtime/test, Bun frontend, Playwright and the three application images had **zero High or Critical findings**. PostgreSQL had **127** blockers and Redis **seven**. These are image package/advisory matches and may change with data or manifests. The image scan was complete and the mandatory policy rejected it. [Infrastructure inventory](feature-18-7b-advisory-dispositions.csv)

`CVE-2026-6653` remains Critical in the scanner. `CVE-2026-137075` was Medium in the hosted evidence and remains escalated. PostgreSQL links libxml2, and the controlled probe confirmed ordinary XML processing for a non-superuser. Neither record proves the exact vulnerable parser path is reachable in FinWallet. No compatible supported fix for both findings was found. There are zero active exceptions and nine inactive proposals. The current gate cannot bind exceptions to exact platform digests and verification topology. The checkout scan and targeted historical frontend environment review do not establish that all Git history is free of credentials. [Targeted remediation](feature-18-7c-final-remediation-assessment.md) · [Inactive proposals](feature-18-7b-proposed-exceptions.json)

| Reliability finding | Observations and next evidence |
| --- | --- |
| Gateway request timeout | The prior local five-second request failed while seeding a deposit. All required hosted gateway cases passed. On recurrence, correlate the failed operation with gateway and database timing. |
| Compose startup deadline during Spring initialization | The earlier local failure left the other services healthy and both migrators complete. Exact-digest local startup and privileges took 80.4s in a later pass. Hosted took 32.9s, 29.0s and 28.9s. On recurrence, collect per-service readiness and backend timing. |
| HTTP read deadline | The local eight-second observation remains open. Representative hosted API stages took 2.3s, 2.2s and 2.4s. Those are stage durations. On recurrence, correlate the named request with backend and dependency evidence. |
| Local PostgreSQL bootstrap connectivity | The earlier default-client failure remains unisolated. A later Homebrew libpq probe passed. Hosted bootstrap passed, with 12s in the initial service initialization step. Recheck the client and Docker reachability on local recurrence. |

None recurred during the three hosted runs. No common cause or fix was established. Local ARM64 and hosted AMD64 used different hosts and should not be treated as an optimization comparison. Local browser stage took 37.9s in the later exact-digest run. Hosted took 11.5s, 9.7s and 10.0s. Reopen reliability work only with recurrence or new evidence. No deadline or retry changes are proposed. Separately, hosted warnings about pinned action metadata targeting Node 20 deserve a small compatibility review. The jobs completed under the runner's action runtime, and the application stayed on Node 22.23.5. [Detailed timings and limitations](feature-18-8a-hosted-ci-verification.md)

## Read-only branch protection assessment

`haujin-25/finwallet` is public with `main` as default. The authenticated account reports repository administration permission. GitHub provides branch protection and branch rulesets for public repositories. API reads reported `protected: false`, “Branch not protected” on the classic endpoint, and empty ruleset and effective branch-rule lists. No configured enforcement or bypass roster was observed. The draft PR is open at the recovery SHA. Its `UNSTABLE` check state does not show that GitHub would prevent a merge. [GitHub ruleset availability](https://docs.github.com/en/repositories/configuring-branches-and-merges-in-your-repository/managing-rulesets/available-rules-for-rulesets) · [Classic branch protection](https://docs.github.com/en/repositories/configuring-branches-and-merges-in-your-repository/managing-protected-branches/about-protected-branches)

The exact emitted check is **Required verification**, from GitHub Actions. Its presence was verified on the recovery revision. UI selectability was not verified. GitHub documents a recent successful run requirement for required status checks, and none of the three observed aggregates passed. Do not create a synthetic success to register the check. [GitHub required check guidance](https://docs.github.com/en/pull-requests/how-tos/merge-and-close-pull-requests/troubleshooting-required-status-checks)

After separate authorization, propose a rule targeting only `main`, requiring pull requests and the exact aggregate check from GitHub Actions. Require current-base evidence, disallow deliberate bypasses, and verify how administrator or app bypasses are handled by the chosen rule. Classic protections can exempt administrators by default. Keep merge queue out of the proposal unless workflow support for its event is added separately. Enabling enforcement while the scanner remains red would block this candidate and any other affected PR that reports the same failing aggregate. Plan with the maintainer before enabling it. No settings changed and no merge-prevention test was attempted.

## Developer reproduction

Use an isolated checkout. Commands below mirror the committed scripts and observed workflow invocations. This documentation phase validated script interfaces and reused the existing execution evidence.

Prerequisites are Bash, Python 3, Java 21, Node 22.23.5, Bun 1.4.4, Docker Engine or Desktop with Compose v2 and Buildx, and `psql` with `\getenv` support. The local backend script was verified with macOS Homebrew libpq 17.4 against PostgreSQL 15. Docker and registry access are needed for image and topology work. Trivy's installer needs curl, tar and shasum and supports macOS ARM64 and Linux AMD64. The browser smoke needs OpenSSL and NSS `certutil`. On Ubuntu, `libnss3-tools` supplies `certutil`, and Playwright's `install --with-deps` supplies Firefox dependencies. On macOS, use NSS and omit `--with-deps` for Firefox.

**Regression from repository root**

```bash
(cd finwallet-api && CI_DIAGNOSTICS_DIR="$(mktemp -d)" bash scripts/ci/local-backend.sh)
(cd finwallet-frontend && CI_DIAGNOSTICS_DIR="$(mktemp -d)" bash scripts/ci/frontend.sh)
```

The backend launcher supplies disposable bootstrap credentials and isolated service ports. Do not point it at existing databases. The frontend launcher expects a clean frontend checkout without `.env` overrides, existing `node_modules` or `.output`. It runs frozen installation, lint, type checks, Vitest, mandatory report checks and runtime verification. Do not delete existing developer state to meet those prerequisites. Use a clean checkout instead. Both gates emit `summary.txt`. The launchers perform report validation automatically.

**Report and security fixture checks from repository root**

```bash
(cd finwallet-api && python3 -B -m unittest discover -s scripts/ci -p 'test_*.py')
(cd finwallet-frontend && python3 -B -m unittest discover -s scripts/ci -p 'test_*.py')
python3 -B -m unittest discover -s finwallet-api/scripts/ci -p security_scan_test.py
actionlint .github/workflows/ci.yml
git diff --check
```

To validate an existing fresh report manually, run `python3 scripts/ci/verify_reports.py target/surefire-reports` from `finwallet-api` against actual Surefire output, or `python3 scripts/ci/verify_reports.py "$vitest_report" "$run_started_ms"` from `finwallet-frontend`, using the absolute report path and UTC epoch milliseconds captured before Vitest ran. The frontend launcher has the full report-generation sequence. The disposable backend launcher normally removes its staging directory, so use its retained summary or a deliberately retained local report. [Backend verifier](feature-18-2-backend-ci-verification.md) · [Frontend verifier](feature-18-3-frontend-ci-verification.md)

**Scanner and image verification from repository root**

```bash
scanner_bin=$(mktemp -d)
bash finwallet-api/scripts/ci/install-trivy.sh "$scanner_bin"
export PATH="$scanner_bin:$PATH"
export CI_TRIVY_CACHE_DIR="$(mktemp -d)"
CI_DIAGNOSTICS_DIR="$(mktemp -d)" python3 -B finwallet-api/scripts/ci/security_scan.py

platform=linux/amd64
# On an ARM64 Docker host, set platform=linux/arm64.
CI_DIAGNOSTICS_DIR="$(mktemp -d)" python3 -B finwallet-api/scripts/ci/container_images.py --platform "$platform"
CI_DIAGNOSTICS_DIR="$(mktemp -d)" python3 -B finwallet-api/scripts/ci/container_images.py --platform "$platform" --security
```

The plain image run checks builds. The security run builds and scans all five images and should return nonzero for the known blockers. Treat `complete: true` with `policy_passed: false` as completed policy rejection. An incomplete or missing report requires scanner or environment investigation. Errors are fail-closed. A reusable scanner cache must pass freshness checks. Do not assume an emulated run proves native platform execution. The container verification script removes its temporary image tags.

**Deployment and real browser smoke from repository root in a clean checkout**

```bash
(cd finwallet-frontend && bun install --frozen-lockfile && CI=true VITE_USE_MOCK_API=false NITRO_PRESET=node-server bun run build)
export PLAYWRIGHT_BROWSERS_PATH="$(mktemp -d)"
(cd finwallet-api/scripts/ci/browser && bun install --frozen-lockfile && node node_modules/playwright/cli.js install --with-deps firefox)
platform=linux/amd64
# Set linux/arm64 on native ARM64 with Docker Desktop, NSS and Firefox installed.
CI_DIAGNOSTICS_DIR="$(mktemp -d)" python3 -B finwallet-api/scripts/ci/deployment_smoke.py \
  --platform "$platform" --artifact finwallet-frontend/.output/server/index.mjs
```

The deployment script runs Playwright itself. Do not substitute a mock browser run or disable TLS. It generates disposable credentials, test data and certificate material, then tears down the isolated Compose project. Preserve the sanitized summary and use its failed stage to distinguish build, readiness, browser and cleanup failures. `CI_KEEP_LOCAL_LOGS=1` is a local debugging option only. Keep those files private. Remove temporary diagnostic directories when their evidence is no longer needed. Never run broad Docker cleanup against unrelated projects. [Deployment procedure](feature-18-6-deployment-smoke-verification.md)

## Repository handover

Local and remote `main` remain `3d0ce638f3eb3947c6b9634dcb5f027491286e34`. Draft [PR #1](https://github.com/haujin-25/finwallet/pull/1) is open and unmerged. The isolated branch `ci/feature-18-hosted-verification` remains at `416e1aae976ad2a7e012a75c8df2ad6ff84c3fa1`. Its history contains the three authorized commits. The initial and recovery trees match, the workflow is byte-identical and the marker is absent. The drill and recovery touched only the workflow file.

| Path or set | Original worktree | Isolated verification worktree |
| --- | --- | --- |
| All 48 approved implementation paths | Local changes relative to main exactly match the verified commit contents. No original-only changed path was identified in the audited set. | Already committed on the branch and exactly enumerated in the [hosted report](feature-18-8a-hosted-ci-verification.md#reviewed-commit-paths). |
| `finwallet-api/docs/feature-18-8a-hosted-ci-verification.md` | Checkpoint copy identical to the verified commit. | Full hosted evidence already preserved as a local edit from 18.8A. |
| `finwallet-api/docs/feature-18-ci-cd-plan.md` | Checkpoint copy identical to the verified commit. | Prior hosted status update preserved, with handover reference added. |
| `finwallet-api/README.md` | Matches the verified commit. | Added handover link. |
| `finwallet-frontend/README.md` | Matches the verified commit. | Added handover link. |
| `finwallet-api/docs/08-testing.md` | Matches the verified commit. | Added reproduction reference. |
| `CHANGELOG.md` | Matches the verified commit. | Added final CI handover entry. |
| `finwallet-api/docs/feature-18-8b-final-ci-cd-review.md` | Absent. | New, untracked local handover. |

Use the isolated verification worktree as the canonical review source because it has the verified commits and newer documentation. Preserve both trees. Copying the original 48 files over it would overwrite the newer hosted evidence and plan. There is no need to replay the duplicate implementation changes onto the verification branch.

Proposed documentation-only commit **`docs: finalize Feature 18 CI handover`** would contain exactly the seven individually named paths in the table. Stage those paths only after approval. A later push to the existing draft branch would trigger a full PR synchronize run despite the documentation-only diff. Expect independent evidence jobs and a failing aggregate while the infrastructure findings remain. Review the fresh report rather than assuming the advisory counts stay fixed. No commit, push, branch protection, merge, publishing or deployment was authorized in 18.8B.

## Fresh verification in 18.8B

The review reconciled Git and GitHub refs, the draft PR state, hosted reports and aggregate inputs, workflow bytes, and the empty exception list. Backend verifier fixtures passed **13/13**, frontend verifier fixtures **11/11** and security policy fixtures **10/10**. Workflow syntax, shell syntax, CLI help, local document references and `git diff --check` passed. The architecture diagram uses plain text. No application test suites, image builds or browser runs were repeated for this documentation-only phase.

## Maintenance and verdicts

- **CI maintainer.** Review workflow and action pins, trusted runner changes, required case policy and diagnostic retention. Keep negative report fixtures and test evidence fail-closed.
- **Infrastructure and security reviewers.** Track vendor fixes and advisory freshness. Validate the actual replacement manifest and rerun affected deployment and financial checks. Review each exception for scope and expiry before any separate approval. Prioritize linked libxml2 exposure.
- **Repository administrator.** Review the proposed documentation commit and status-check configuration separately. Keep the draft unmerged until an authorized decision and a passing required gate. Keep hosted evidence, integration review, release approval and deployment as separate decisions.

**CI engineering — FEATURE 18 CI ENGINEERING COMPLETE**

**Hosted verification — HOSTED VERIFICATION COMPLETE**

**Application release — NOT READY FOR RELEASE**

**Repository integration — READY FOR AUTHORIZED INTEGRATION REVIEW**

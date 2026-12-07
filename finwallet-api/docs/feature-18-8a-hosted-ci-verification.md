# Feature 18.8A — Hosted CI verification

## Pre-push checkpoint

| Item | Proposed or observed state |
| --- | --- |
| Local branch and base | `main`, `3d0ce638f3eb3947c6b9634dcb5f027491286e34` |
| Remote | `github.com/haujin-25/finwallet`. Read-only lookup returned only `main`, at the same SHA. GitHub CLI authenticated a read-only API request as `haujin-25`. Write access has not been exercised. |
| Verification branch | `ci/feature-18-hosted-verification`, absent locally and remotely at audit time |
| Commit plan | One commit titled `ci: add FinWallet hosted verification gates`. Create it in an isolated worktree and stage only the reviewed paths below. |
| Draft PR | `Verify FinWallet CI on GitHub-hosted Linux AMD64`, targeting `main`. Keep draft and auto-merge off. |
| Trigger | Opening the draft PR triggers the existing `pull_request` workflow. A branch push without the PR does not trigger the `main`-only push workflow. |
| Expected resource use | Five parallel Ubuntu 24.04 evidence jobs and one aggregate job. Configured timeouts sum to 125 runner-minutes, excluding queue time and without assuming each job uses its full budget. The longest evidence job plus aggregate has a configured 40-minute combined budget. No hosted timings or billed usage have been measured. |
| Expected gate outcome | The image job is expected to complete its scan and reject applicable PostgreSQL and Redis findings. The last complete scan had 134 blockers. Other jobs can independently report evidence. Required verification is expected to fail. A fresh advisory database can change the counts. |

The Git index was empty. The visible changes were reviewed against the CI plan. Local environment overrides, certificates, build output, dependency directories, databases, scanner output and browser artifacts are excluded. The previously tracked frontend `.env` was examined from the reachable history. It contained public loopback and mock-mode settings. This was a targeted history check. The isolated 48-path candidate snapshot over the existing source tree passed Trivy checkout secret detection with zero findings and passed `actionlint`.

Approval must cover creating the named local branch, making the reviewed commit, pushing that branch, and opening the draft PR. Additional fixes and the failure and recovery drill need separate approval. The repository's `main` branch and remote settings are outside this operation.

## Reviewed commit paths

- `.github/workflows/ci.yml`
- `CHANGELOG.md`
- `finwallet-api/.dockerignore`
- `finwallet-api/.mvn/wrapper/maven-wrapper.properties`
- `finwallet-api/Dockerfile`
- `finwallet-api/README.md`
- `finwallet-api/docs/08-testing.md`
- `finwallet-api/docs/feature-18-2-backend-ci-verification.md`
- `finwallet-api/docs/feature-18-3-frontend-ci-verification.md`
- `finwallet-api/docs/feature-18-4-integration-infrastructure-verification.md`
- `finwallet-api/docs/feature-18-5-docker-build-verification.md`
- `finwallet-api/docs/feature-18-6-deployment-smoke-verification.md`
- `finwallet-api/docs/feature-18-7-security-and-ci-verification.md`
- `finwallet-api/docs/feature-18-7a-advisory-inventory.csv`
- `finwallet-api/docs/feature-18-7a-vulnerability-remediation.md`
- `finwallet-api/docs/feature-18-7b-advisory-dispositions.csv`
- `finwallet-api/docs/feature-18-7b-infrastructure-risk-assessment.md`
- `finwallet-api/docs/feature-18-7b-proposed-exceptions.json`
- `finwallet-api/docs/feature-18-7c-final-remediation-assessment.md`
- `finwallet-api/docs/feature-18-ci-cd-plan.md`
- `finwallet-api/scripts/ci/backend.sh`
- `finwallet-api/scripts/ci/browser/bun.lock`
- `finwallet-api/scripts/ci/browser/package.json`
- `finwallet-api/scripts/ci/browser/smoke.mjs`
- `finwallet-api/scripts/ci/container_images.py`
- `finwallet-api/scripts/ci/deployment_smoke.py`
- `finwallet-api/scripts/ci/install-trivy.sh`
- `finwallet-api/scripts/ci/local-backend.sh`
- `finwallet-api/scripts/ci/required-tests.json`
- `finwallet-api/scripts/ci/security_scan.py`
- `finwallet-api/scripts/ci/security_scan_test.py`
- `finwallet-api/scripts/ci/test_verify_reports.py`
- `finwallet-api/scripts/ci/verify_reports.py`
- `finwallet-api/scripts/ci/vulnerability-exceptions.json`
- `finwallet-api/src/test/java/finwallet_api/database/MigrationUpgradeIntegrationTest.java`
- `finwallet-api/src/test/java/finwallet_api/database/RuntimePrivilegesIntegrationTest.java`
- `finwallet-frontend/README.md`
- `finwallet-frontend/bun.lock`
- `finwallet-frontend/package.json`
- `finwallet-frontend/scripts/ci/frontend.sh`
- `finwallet-frontend/scripts/ci/required-tests.json`
- `finwallet-frontend/scripts/ci/runtime.py`
- `finwallet-frontend/scripts/ci/test_verify_reports.py`
- `finwallet-frontend/scripts/ci/verify_reports.py`
- `finwallet-frontend/src/config/env-policy.test.ts`
- `finwallet-frontend/src/services/api/transfer.server.test.ts`
- `finwallet-frontend/src/services/api/wallet-activity.server.test.ts`
- `finwallet-api/docs/feature-18-8a-hosted-ci-verification.md`

## Initial hosted results

The user approved the four checkpoint operations. The candidate was rechecked against the approved snapshot and was scanned again with zero checkout secret findings. Only the 48 reviewed paths were committed and pushed. The original working tree and local and remote main remained at the checkpoint revision and state. The draft PR is open and unmerged.

- Branch `ci/feature-18-hosted-verification`, commit `cbf8fec12c634dfb40330a505c97390f4491a746`. [Draft pull request #1](https://github.com/haujin-25/finwallet/pull/1)
- Run `47745167898`, `pull_request` event, 2026-12-07 **03:50:59–03:53:52 UTC**. The head SHA above and GitHub's synthetic PR test merge `1fb2d8a030ab25e92330e91ab80cfd474f28ddcc` are distinct. The latter appears in scan evidence and has the unchanged main SHA and verified branch SHA as parents. [Hosted workflow run](https://github.com/haujin-25/finwallet/actions/runs/47745167898)
- All six jobs used the GitHub Actions runner group with label `ubuntu-24.04`. Setup logs identify Ubuntu 24.04.5. Linux AMD64 is evidenced by x64 tool paths, native PostgreSQL startup, and the image and Compose verification. The aggregate checks outcomes and does not start application services.

| Job | Runner elapsed | Conclusion | Evidence |
| --- | ---: | --- | --- |
| Backend regression | 1m44s | Success | 350 Surefire tests, zero failures, errors or skips. 25 mandatory suites. |
| Frontend regression | 51s | Success | 155 tests across 16 files, 144 mandatory cases, clean lint and type checks, production build and runtime policy. |
| Dependency and secret verification | 26s | Success | Checksum-verified Trivy, five complete targets, zero advisories and zero reported checkout secrets. |
| Docker build verification | 2m07s | Failure | All three application images built and passed inspection. Complete five-image scan rejected 134 blocking records. |
| Deployment topology verification | 2m44s | Success | Native Compose deployment, restricted identities, real financial posting, Firefox evidence, restart and clean reconciliation. |
| Required verification | 3s | Failure | Actual five inputs included a failed container job. The other four succeeded. |

Wall-clock duration was **2m53s**. Summed job elapsed time was **7m55s**, which is not billed runner usage. Measured steps include backend verification 76s, frontend verification 31s, dependency assessment 15s, image build/inspection/scan 117s, BFF compilation 7s, Firefox installation 18s and deployment smoke 130s. Deployment was the longest job. One run is insufficient to claim a speedup.

### Application evidence

The backend used Temurin 21.0.13 for the test job. The committed Maven wrapper enforces the Maven 3.10.1 distribution SHA-256 when downloading. The hosted command passed using that wrapper, and the retained artifact does not separately show checksum-invocation output. PostgreSQL 15.20 and Redis readiness, Flyway bootstrap and restricted runtime grants passed. The mandatory policy confirmed both migration upgrade cases, both restricted-role cases, 19 gateway executions across 18 required methods, eight Redis rate-limit tests, seven password recovery tests and the required concurrency and atomicity cases. The retained sanitized summary reports the aggregate instead of uploading raw per-suite XML.

Bun 1.4.4 and Node 22.23.5 passed the frozen installation and runtime checks. Lint reported zero warnings, TypeScript passed and Vitest reported zero failures, skips or todos. Release configuration rejected missing and HTTP upstreams, production mock mode, unsupported mock flags and a release runtime environment override. The clean production build and canary checked server-only configuration isolation.

Both PostgreSQL instances, Redis, backend and gateway were healthy. Both migrators and TLS initialization exited successfully. The smoke observed the effective backend database identity `finwallet_runtime`. Protected DDL and history writes failed with SQLSTATE 42501. Internal gateway HTTPS and invalid provider authentication were checked. Financial assertions covered 1000 sen deposit, 250 sen refund, duplicate gateway evidence, transfer idempotency, conflicting-key and insufficient-funds rejection, isolated wallet activity, and committed funds surviving restart. Final reconciliation reported zero discrepancies. Compose cleanup succeeded.

Playwright **1.65.2** installed Firefox **159.0**, revision **1572**, on Ubuntu 24.04.5 AMD64. All three scenarios passed with zero failed, skipped or retried scenarios. Protected-session verified a secure HttpOnly cookie and no token or server-only endpoint in browser-accessible state. Transfer-history verified real posting. Logout-isolation verified cookie cleanup, refresh-family revocation and absence of the prior account's wallet data. Final browser transfer balances were 675/325 sen, with two balanced journals. The combined browser stage took **11.5s**.

### Security evidence and failure classification

Both scanners checksum-verified Trivy **0.76.2**. Vulnerability data was updated **2026-12-07 01:06:13 UTC** and the image Java database **2026-12-07 01:00:23 UTC**. The repository report had `complete: true` and `policy_passed: true`. It assessed 119 Maven-runtime, 42 Maven-test, 604 frontend and two browser-test packages, and scanned 484 checkout files. The active exception list was empty.

The image report had `complete: true`, `policy_passed: false`. Backend, gateway and migrator all ran the image checks with Java **21.0.13.1**, UID:GID **10001:10001** and the configured pinned Temurin runtime base. Image sizes were 363,126,456 bytes for backend and gateway and 421,950,927 bytes for migrator. Compose base, Redis, Mailpit and combined configurations passed validation. All five image scan targets were present. PostgreSQL retained **4 Critical and 123 High** records and Redis retained **7 High** records. The exact blocking keys match the historical set of 134 across 67 advisory IDs. Application images had no High or Critical records. CVE-2026-6653 stayed Critical. CVE-2026-137075 moved from Unknown to Medium in the fresh scan and remains escalated for remediation. The sole container job failure was the policy rejecting completed evidence. No scanner, download or build failure accounted for it.

The hosted aggregate received `CONTAINER_RESULT=failure` and `success` for the other four inputs and exited unsuccessfully. This establishes actual hosted rejection of a failed mandatory job. Cancellation, skip and missing-result cases remain covered by local simulations. The hosted drill described below adds a separate ordinary-job failure.

### Diagnostics and reliability

All five expected artifacts were downloaded and reviewed. They contained four summaries and two structured scanner reports across five archives. GitHub metadata confirmed 14-day retention and December 21 expiry. Allowed-file and Trivy credential checks found no sensitive material. No raw Maven output, test browser files, unredacted environment files, keys or session data were found in the retained set. Raw workflow logs were inspected privately and were not added to the repository.

Hosted Compose startup and restricted privileges took **32.9s**, deposit/refund **4.1s**, representative API checks **2.3s** and the browser stage **11.5s**. The comparable local ARM64 exact-digest run recorded 80.4s, 54.6s, 34.1s and 37.9s. The gateway timeout, Spring/Compose startup deadline, HTTP read deadline and local PostgreSQL bootstrap failure did not recur. Their causes remain open. The hosted backend service-initialization step took 12s. Separate migrator, Spring startup and gateway readiness durations and runner saturation metrics were not retained in the sanitized summaries.

GitHub emitted compatibility warnings that several pinned actions declaring Node 20 were forced onto the actions-runner Node 24 runtime. The steps completed and application Node remained 22.23.5. Review pinned action runtime support separately. No corrective commit was needed or pushed.

## Controlled failure drill and recovery

The user separately approved both commits and pushes to the existing verification branch. Each commit changed only `.github/workflows/ci.yml`. The isolated worktree's documentation changes remained unstaged. Both workflow revisions passed `actionlint` and `git diff --check`.

The drill commit `7cf4bc67e4247e6022235179471ef2a04db0cb4c` ran from **04:00:32 to 04:03:36 UTC** on 2026-12-07. The normal backend step passed **350 tests** and verified **25 mandatory suites**. Then the controlled step printed `FINWALLET_18_8A_BACKEND_DRILL` as an output line and exited 1. The existing always-upload step succeeded. Required verification received `BACKEND_RESULT=failure` and `CONTAINER_RESULT=failure`, with success for the other three prerequisites. Its first comparison checks the backend result, so the deliberate backend failure independently fails the aggregate. The image report separately confirms completed policy rejection. [Hosted drill run](https://github.com/haujin-25/finwallet/actions/runs/47746197781)

Recovery commit `416e1aae976ad2a7e012a75c8df2ad6ff84c3fa1` removed only the step. A byte comparison confirmed the workflow matched the pre-drill file. The entire recovery commit tree matches the initial hosted candidate tree. The marker and drill step are absent from the active workflow. Hosted recovery finished successfully for all non-image prerequisites from **04:08:17 to 04:11:14 UTC** on 2026-12-07. Neither the drill step nor its marker appeared in the hosted recovery logs. [Hosted recovery run](https://github.com/haujin-25/finwallet/actions/runs/47747102143)

| Job | Initial | Drill | Recovery |
| --- | --- | --- | --- |
| Backend regression | Success, 104s | Deliberate step failed, 128s | Success, 109s |
| Frontend regression | Success, 51s | Success, 56s | Success, 51s |
| Dependency and secret verification | Success, 26s | Success, 23s | Success, 28s |
| Docker build verification | Policy failure, 127s | Policy failure, 94s | Policy failure, 95s |
| Deployment topology verification | Success, 164s | Success, 175s | Success, 168s |
| Required verification | Failure, 3s | Failure, 3s | Failure, 2s |

The drill took **184s** elapsed and **479s** summed job time. The hosted drill produced all five expected artifact archives. Review found only allowlisted summaries and structured reports, with zero credential findings from the artifact scan. Startup and privileges took 29.0s, deposit and refund 4.0s, representative financial API checks 2.2s and browser verification 9.7s. All three browser scenarios and zero-discrepancy reconciliation passed. The image scanner kept the same 134 blocking records. The aggregate was already red from image policy in the initial run.

The recovery took **177s** elapsed and **453s** summed job time. Backend regression returned to success with 350 passing tests, zero failures, errors or skips, and 25 mandatory suites. Frontend verification again passed 155 tests and 144 mandatory cases. The dependency and secret job completed with passing policy. All five recovery archives were available and passed the same local filename and secret checks. All three Firefox scenarios passed with zero retries and financial reconciliation reported zero discrepancies. Startup and privileges took 28.9s, deposit and refund 4.1s, representative financial API checks 2.4s and browser verification 10.0s. Restart persistence and disposal of the Compose environment passed.

The initial, drill and recovery scans have the same 134 blocking package/advisory records. Required verification observed backend failure during the drill and backend success after recovery. It failed in all three runs because the image policy independently rejected completed evidence. No corrective commit or additional remote change was needed. The four reliability findings and pinned-action runtime warnings remain open.

The draft PR remains open and unmerged at the recovery commit. The original working tree and local and remote main stayed unchanged. This report is a local update in the isolated verification worktree, outside both approved commits. No exception, branch protection, publishing or deployment change was made.

## Readiness

- **Hosted CI verification — HOSTED VERIFICATION COMPLETE.** Initial run, controlled failure and recovery all produced hosted evidence.
- **Application — NOT READY FOR RELEASE.** Infrastructure image blockers remain, including unresolved libxml2 issues. No exception is active.
- **Feature 18.8B — READY FOR FINAL REVIEW.** Starting that review requires explicit approval. Any branch protection or release decision remains separate.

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

## Hosted results and release status

Approval pending. Hosted run, drill, recovery, runner architecture, timings, artifacts and test counts remain unobserved. The image findings still block application release. See the [security assessment and hosted runbook](feature-18-7c-final-remediation-assessment.md).

# Feature 19.2A correlation verification correction

## Hosted failure and evidence

[Run 47786149689](https://github.com/haujin-25/finwallet/actions/runs/47786149689) passed funding, admin gateway evidence replay, transfer and all three browser scenarios. The deployment gate then stopped at `No authenticated backend-to-gateway correlation found.` The BFF response-ID assertion had passed. The signed-callback, restart and reconciliation checks had not run.

The failed checker read the last 500 physical Compose log lines from each of the backend and gateway containers at the end of browser testing. It discarded non-JSON lines and selected Spring `gateway_request` and simulator `http_completed` records by service/event, then intersected their validated `correlationId` fields. It did not select a particular payment, distinguish dispatch from evidence retrieval, or require a successful simulator response. It attempted to find gateway events after subsequent API calls, browser actions and ledger checks. Spring logs formatted Hibernate SQL with multiple physical lines per statement. A recent BFF-linked HTTP record can remain in the tail after an older gateway call has fallen out.

The hosted artifact retained the failed assertion and service states. It has no raw log tail, event counts, validated root counts or wire headers. The exact historical point of loss therefore remains **insufficient evidence**. It cannot be classified as missing transmission, authentication/context rejection, missing structured output or truncation on that runner. The **tail-based evidence-collection defect is confirmed independently**. A deterministic reproduction kept valid gateway JSON and a newer BFF link, inserted 500 unrelated backend lines after the matching Spring event, and produced the identical assertion failure. Previously retained regression output also contains 39 authenticated dispatch matches, including real records that a later 500-line slice excludes. These results establish that the old harness could reject valid evidence.

## Deployed path and coverage gap

The Spring request filter establishes its own UUID before application handling. Deposit creation commits and schedules provider work independently. The scheduled dispatcher opens a fresh root for each candidate, then uses the simulator HTTP adapter outside the wallet-locking transaction. That adapter forwards a validated root as `X-Correlation-ID` with its existing bearer authentication. The simulator accepts one validated value only after authenticating the caller and emits its completion event within the restored-on-close scope. An authorized admin evidence retrieval uses the same HTTP client, with the admin request's server-generated root instead of the scheduler's root.

The signed callback belongs to a later gateway worker and has an independent worker root. Spring establishes another new root on callback ingress and the gateway links the validated successful response ID. The callback does not inherit the dispatch or retrieval root.

Hosted Maven passed 354 tests, including 20 gateway integration tests. The focused header test supplied a synthetic inbound root directly to the gateway and verified trusted versus unauthenticated behavior and Spring's public-ID policy. Financial integration tests already drive actual dispatch and callback state transitions. Logging fixtures cover scope restoration, detached work and transaction-completion outcomes. Those tests did not execute Docker log collection after several other operations or require a join for a named deployed operation. A focused disposable ARM64 TLS probe settled one deposit and collected one real matching scheduled dispatch root and one matching signed-callback response ID. This reproduced the application path without rerunning the full local deployment suite.

## Correction

The smoke checker now collects the Compose log **operation window** beginning before its representative deposit and immediately reads it after the existing admin gateway evidence lookup. It uses the lookup's server-generated Spring response ID to require a Spring `gateway_request` for `retrieve`, status 200, and a simulator `http_completed` record with status 200 and the same root. Unrelated traffic, dispatch records and unauthenticated responses cannot satisfy this assertion. The workflow still exercises asynchronous deposit dispatch, verifies signed provider evidence and checks duplicate replay. It also requires the gateway's successful callback response ID to match a Spring 204 request with its own root, distinct from the lookup and worker roots.

The BFF check remains a separate response-ID join within the browser window. On failure or success the uploaded summary contains only fixed event categories, counts and assertion outcomes. No root values, request headers, financial identifiers, payloads or raw log output are written to the summary. Both checks still fail closed before restart and reconciliation. This is a harness-only change. Application source, financial transaction boundaries, authentication, TLS, timeouts, retry behavior, security policy and vulnerability exceptions were kept intact.

## Verification

```bash
python3 -B -m unittest discover -s finwallet-api/scripts/ci -p deployment_correlation_test.py
actionlint
git diff --check
```

Six mandatory deployment fixtures passed. They cover early evidence followed by 600 unrelated lines, both Compose-prefixed and bare JSON, operation/status filtering, interleaved unrelated roots and untrusted responses, missing or invalid IDs, independent callback roots and missing BFF linkage. Python syntax validation, actionlint and whitespace checks passed. Existing Maven and frontend hosted evidence remains applicable because neither application changed.

A second targeted probe was set up to run the corrected matcher against a live admin evidence lookup. Its disposable images built, but Compose exited nonzero during service startup, before HTTPS registration or the lookup. The project was cleaned up. That attempt yielded no evidence for the corrected deployed matcher and did not establish a new cause for the existing startup finding. No further local deployment was attempted. The passing focused deposit probe exercises the application path, while the corrected matcher is verified by the deterministic fixtures. The next hosted run must verify them together.

## Proposed corrective hosted verification

The current candidate consists of these six paths. The verification report includes its existing uncommitted hosted results.

- `.github/workflows/ci.yml`
- `finwallet-api/scripts/ci/deployment_smoke.py`
- `finwallet-api/scripts/ci/deployment_correlation_test.py`
- `finwallet-api/docs/feature-19-2a-correlation-correction.md`
- `finwallet-api/docs/feature-19-2-logging-and-correlation-verification.md`
- `finwallet-api/docs/feature-19-observability-plan.md`

Subject to approval, from `/Users/jin/Developer/finwallet-feature-19` on `feature/19-observability`:

```bash
test "$(git rev-parse HEAD)" = cb2a8f89edaf40195f18f43dfeb3f1a8b3a53a0f
git add -- .github/workflows/ci.yml \
  finwallet-api/scripts/ci/deployment_smoke.py \
  finwallet-api/scripts/ci/deployment_correlation_test.py \
  finwallet-api/docs/feature-19-2a-correlation-correction.md \
  finwallet-api/docs/feature-19-2-logging-and-correlation-verification.md \
  finwallet-api/docs/feature-19-observability-plan.md
git diff --cached --name-status
git diff --cached --check
git commit -m 'fix: correct cross-service correlation verification'
git push https://github.com/haujin-25/finwallet.git feature/19-observability
```

The push would update existing [draft PR #2](https://github.com/haujin-25/finwallet/pull/2) and trigger its existing `pull_request` synchronize workflow targeting main. It requires no new PR, trigger change or manual dispatch. The expected run passes backend, frontend, dependency and secret verification and deployment. The deployment job must confirm trusted HTTPS, restrictions, financial operations, all three kinds of correlation evidence, browser scenarios, restart persistence, zero reconciliation discrepancies and cleanup. Docker must build and complete all image targets. A completed image-policy rejection remains expected if the blocking infrastructure findings persist and must leave Required verification failed. The last complete scan had 134 blocking records and zero active exceptions.

The gateway request timeout, Compose startup deadline, HTTP read deadline, local PostgreSQL bootstrap connectivity failure and intermittent Docker build failure remain open. Deployment acceptance is incomplete and Feature 19.3 remains on hold pending hosted re-verification.


## Verdicts

| Decision | Result |
| --- | --- |
| Confirmed evidence-collection defect | **CORRELATION DEFECT CORRECTED**. The reproduced tail-loss condition is covered by the corrected matcher and fixtures. The historical runner's exact loss remains unproven. |
| Corrective candidate | **READY FOR AUTHORIZED HOSTED REVERIFICATION**. No corrective commit or push has been made. |
| Deployment | **DEPLOYMENT ACCEPTANCE INCOMPLETE**. Live verification of the corrected gate, restart persistence and zero-discrepancy reconciliation are pending. |
| Feature 19.3 | **NOT READY**. |

## Authorized corrective hosted result

The six reviewed paths passed all six focused fixtures, Python syntax validation, actionlint and `git diff --check`. Pinned Trivy checkout verification scanned 492 files and found zero secrets. The correction changed smoke evidence collection, its mandatory fixture step and documentation. Application code, triggers, deadlines, retries, security policy and the empty exception list were unchanged. Full local application suites and local deployment were not repeated.

Corrective commit `2fe1c04928575340ecfec36f71364067141e4d2a` updated existing [draft PR #2](https://github.com/haujin-25/finwallet/pull/2). [Run 47794658194, attempt 1](https://github.com/haujin-25/finwallet/actions/runs/47794658194) triggered by `pull_request` on December 7, 2026 and ran from 09:54:04 to 09:57:01 UTC. The GitHub test merge `8c4a530a4cd1291a2ea3a88c111f937bbd8277c9` had main and the approved corrective commit as parents. Its tree `1ca74cb30c8c16934b33df30efb95847cb143c93` exactly matched the corrective commit tree. The native Linux AMD64 GitHub runner used Ubuntu 24.04.5 LTS, image `20261129.29.1`.

| Hosted job | Time | Result |
| --- | ---: | --- |
| Backend regression | 1m55s | Passed. 354 tests and 26 mandatory suites, zero failures, errors or skips. PostgreSQL, Redis, Flyway and restricted runtime grants passed. This includes existing correlation and transaction-aware logging cases. |
| Frontend regression | 44s | Passed. 156 tests across 16 files and 145 mandatory cases, zero failures, skips or todos. Frozen installation, ESLint, TypeScript, production build and compiled Node runtime policy checks passed. |
| Dependency and secret verification | 27s | Passed. Complete Maven runtime/test, frontend, browser-test and checkout evidence with zero reported findings. |
| Docker build verification | 1m21s | Completed all three AMD64 image builds and inspections and all five scan targets. The image policy correctly rejected the findings. Each application image ran Java 21.0.13.1 and UID:GID 10001:10001. |
| Deployment topology verification | 2m47s | Passed, including all six hosted correlation fixtures, all three live correlation joins, three browser scenarios, restart, reconciliation and cleanup. |
| Required verification | 4s | Failed as required. Received success from backend, frontend, dependency security and deployment, and failure from image policy. |

All five expected artifacts were downloaded and a separate targeted artifact scan found zero secrets. The available deployment summaries contain only fixed labels, counts and outcomes for correlation.

### Deployment evidence

Both PostgreSQL instances, Redis, the gateway and Spring became healthy. Both migrations and TLS initialization exited zero. Trusted HTTPS, invalid gateway credential rejection and restricted user permissions passed, including denied DDL, ledger/payment deletion and audit/history writes with SQLSTATE 42501. Startup and infrastructure took 32.9 seconds. Registration and authentication passed. The deposit/refund smoke took 4.1 seconds and the representative API stage took 3.0 seconds, including verification that the backend used `finwallet_runtime` after financial posting. No standalone registration duration was published. The run verified a 1,000-sen deposit, a 250-sen partial refund, one signed gateway receipt with two balanced legs, transfer replay and conflicts, insufficient-funds rejection and account isolation.

| Live check | Required evidence collected and matched |
| --- | --- |
| Spring-to-simulator | One successful Spring retrieval and one simulator completion with valid roots. Both matched the exact server-generated response anchor from the authorized deposit evidence lookup. |
| Signed callback | One successful callback and one Spring 204 response. The gateway's validated response ID joined to the independent Spring callback root, distinct from the retrieval and worker roots. |
| BFF-to-Spring | 15 validated BFF response links matched Spring request IDs, out of 17 observed Spring requests in the browser window. |

Playwright 1.65.2 with Firefox 159.0 passed protected-session, transfer-history and logout-isolation. The 11.7-second browser stage verified 675/325 sen, two balanced journals and one revoked refresh family. Migration rerun and service restart preserved migration histories and balances. Financial reconciliation passed with **zero discrepancies**, and disposable containers, volumes and networks were removed.

### Release and follow-up

Trivy 0.76.2 used the vulnerability database updated December 7 at 07:04:39 UTC and the Java database updated at 01:00:23 UTC. Complete image evidence reported four Critical and 123 High records for PostgreSQL, and seven High for Redis. The **134 infrastructure blockers** correspond to 67 unique advisory IDs. No Critical or High records were reported in the backend, gateway or migrator images. CVE-2026-6653 remains Critical and CVE-2026-137075 remains Medium and escalated. No vulnerability exceptions are active. The red aggregate represents the confirmed policy rejection, with no build, scanner or deployment failure.

The previously documented gateway request timeout, Compose startup deadline, HTTP read deadline, local PostgreSQL bootstrap connectivity failure and intermittent Docker image build failure remain open. None recurred during this hosted run. Hosted verification does not reproduce the local PostgreSQL client environment. Passing this corrected run demonstrates the live matcher works. The exact cause of the original hosted correlation failure remains unproven. This is correlation evidence rather than distributed tracing.

**Feature 19.2 implementation, correlation verification, hosted verification and deployment acceptance are complete. The application remains not ready for release. Feature 19.3 is ready to proceed with separate approval.** The evidence updates remain local. No additional commit, push, rerun or PR change was made.

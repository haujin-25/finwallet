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

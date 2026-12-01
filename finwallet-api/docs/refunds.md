# Refunds and payment reversals

A refund is a new funding operation linked to one completed HTTP-simulator payment. It uses the original currency, wallet, provider and merchant. The compensating journal uses the same funding ledger and settlement account as the original operation. Existing journal entries remain intact.

## Eligible operations

| Original operation | Who can initiate | Refund movement |
| --- | --- | --- |
| Completed external deposit | Wallet owner | Customer refund. Reserve available wallet funds first. Definitive success debits the wallet. |
| Completed external withdrawal | Administrator | Payout return. No wallet debit or reservation. Definitive success credits the original wallet. |
| Internal transfer | Existing trusted reversal entry point | Administrative correction through the existing transfer reversal workflow. |
| Pending or failed funding, simulated in-process payments, or another refund | Ineligible | No new refund operation. |

Deposit refunds and payout returns can be full or partial. The sum of pending and completed refunds cannot exceed the original settled amount. Pending includes uncertain outcomes. A definitive failure or a safe pre-dispatch cancellation frees the occupied refund capacity. Use a new idempotency key for an intentionally new refund after failure.

## API contracts

| Endpoint | Result |
| --- | --- |
| `POST /api/funding/{originalReference}/refunds` | Owner creates a deposit refund. |
| `POST /api/admin/funding/{originalReference}/refunds` | Administrator initiates a simulated payout return. |
| `GET /api/refunds/{reference}` | Owner reads the refund and its original funding reference. |
| `GET /api/admin/refunds/{reference}/reconciliation` | Read-only comparison of local state and signed gateway evidence. |
| `POST /api/admin/funding/{reference}/gateway-reconcile` | Fetch and apply verified late evidence using the refund reference. |
| `POST /api/withdrawals/{reference}/cancel` | Owner can cancel a deposit refund before dispatch. |

A create request is JSON with positive whole-sen `amount` in the [canonical format](monetary-contract.md) and `idempotencyKey`. A first request and a matching retry return 201 with the same refund reference. The receipt includes `originalReference`, `kind`, `status`, amount, currency and timestamps. A changed amount for a reused key, an ineligible original, a frozen wallet, or an exceeded cumulative limit returns 409. Insufficient available wallet funds returns 422. Another wallet's original or refund returns 404 on owner routes. Administrator operations require ROLE_ADMIN. New requests require enabled HTTP simulator mode.

```sh
curl -sS "$API/funding/$DEPOSIT_REFERENCE/refunds" -H "Authorization: Bearer $JWT" \
  -H 'Content-Type: application/json' --data '{"amount":200,"idempotencyKey":"refund-demo-1"}'

curl -sS "$API/admin/refunds/$REFUND_REFERENCE/reconciliation" \
  -H "Authorization: Bearer $ADMIN_JWT"
```

## States and holds

| State | Meaning |
| --- | --- |
| REQUESTED | The operation and any required hold committed. FinWallet has not claimed a dispatch attempt. |
| PROCESSING | A dispatch claim or attempt committed before HTTP submission. The external result is unresolved. |
| UNKNOWN | A processing deadline passed. Funds and capacity stay protected while evidence is missing. |
| COMPLETED | Verified success posted a compensating pair of journal entries. |
| FAILED | Verified definitive failure, or documented cancellation of a debit refund before dispatch. No refund journal is posted. |

Both initiation and dispatch eligibility use the wallet lock. A freeze taking the lock before dispatch blocks new refund initiation and submission. A previously claimed operation can still receive definitive late settlement while frozen. Refund initiation and concurrent transfers use the same available-balance calculation. Deposit refunds reuse the withdrawal expiry policy and its review queue. Payout returns have a persisted deadline tested when dispatching and reading status. They keep refund capacity occupied after the deadline and never reserve wallet funds.

## Evidence and recovery

FinWallet sends refunds to the gateway's authenticated POST /refunds route with a stable refund identity and original payment transaction reference. The gateway locks the original externally completed payment and independently enforces the remaining amount, direction, merchant, and currency. Its outbox signs the original and refund references along with the other event fields. FinWallet uses the existing HMAC verification and provider receipt. It rechecks the original, cumulative cap, and refund state under its wallet lock before settlement.

The provider receipt, reservation update, compensating journal, and audit event commit together. Duplicate delivery is safe. Contradictory terminal events are retained as conflicts and leave the first verified result intact. A failed write rolls back the receipt and ledger, so the same event can retry. An unknown result cannot be treated as a failure from elapsed time alone.

The administrator comparison reports instruction or terminal mismatches, missing provider evidence, or verified outcomes that still need application. It also flags recorded contradictory evidence. A successful comparison is a point-in-time view. Callback processing may race that view. Use the reconcile POST to apply trusted late evidence, or review the conflicting receipts through approved operator access. Keep unresolved holds in place and do not issue a replacement refund with another key while an earlier attempt is uncertain. An overdue payout return with no terminal evidence stays unresolved and has no automatic redrive.

Local ledger reconciliation also checks refund links, aggregate caps, journal directions, and applied receipts. This feature compares one refund at a time with the simulator. It does not ingest an external provider statement or enumerate unmatched gateway-side payments across all accounts.

## Deployment

Apply FinWallet V18 and gateway V2 to their respective databases before starting either updated process. Coordinate the rollout and stop funding writers while applying migrations. V18 links refunds and validates receipt identity without editing historical journal legs. Gateway V2 preserves prior payments and derives the outcome of existing outbox records from their stored JSON. Keep the same merchant and both gateway secrets for outstanding work. [Gateway setup](external-gateway-simulator.md) · [Runtime database roles](database-runtime-roles.md)

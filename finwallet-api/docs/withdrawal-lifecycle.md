# Withdrawal lifecycle

A withdrawal request and its reservation commit together under the wallet write lock. FinWallet uses integer sen. The existing funding status keeps its three values. The optional withdrawalState field identifies the active stage or a safe cancellation.

| From | Trigger | To | Balance and hold |
| --- | --- | --- | --- |
| No operation | An active wallet accepts a funded request with an available settlement route | PENDING / AWAITING_DISPATCH | Reserve the amount. Posted balance stays unchanged. |
| Awaiting dispatch | The first dispatcher claims an unexpired reservation on an active wallet | PENDING / PROCESSING | Keep the hold. After the claim commits, dispatch may have happened. |
| Awaiting dispatch | Owner cancellation or reservation deadline | FAILED / CANCELLED | Release the hold once. No journal entry or provider event. |
| Processing | Provider timeout or the processing deadline passes | PENDING / UNKNOWN | Keep the full hold. Record review time and expose the operation to administrators. |
| Processing or unknown | Trusted definitive success | COMPLETED | Release the hold, debit the wallet, and append both journal legs atomically. |
| Processing or unknown | Trusted definitive failure | FAILED | Release the hold once. Posted balance stays unchanged and there are no journal legs. |

Matching idempotency keys replay the current operation state. Repeating an owner cancellation returns the cancelled operation. Cancellation after dispatch conflicts. Matching terminal simulator confirmations replay without another journal entry. A conflicting confirmation or confirmation for a safely cancelled withdrawal returns a conflict.

## Freeze policy

A frozen wallet cannot start a withdrawal or claim an awaiting one. The owner can still cancel an undispatched withdrawal, and the reservation deadline still applies. Unfreezing makes an unexpired undispatched withdrawal eligible again. It never dispatches the withdrawal automatically.

If a dispatch claim commits first, a later freeze cannot establish that the payment was never sent. Processing and unknown holds stay reserved. Definitive late success or failure can settle while the wallet is frozen. Unfreezing an unknown withdrawal leaves its hold and review status intact and cannot enable another dispatch.

## Expiry and operator response

The sweep selects a bounded batch of due operations and handles each in a separate transaction. It skips busy wallets, rechecks the deadline and stage under the wallet lock, and retries unresolved work on later runs. A rollback leaves the hold and deadline in place. Cancellation, dispatch, review, and settlement transitions write centralized audit events in their transaction.

Administrators can inspect `GET /api/admin/withdrawals/review` for unknown withdrawals and their review timestamps. Set a review interval, monitor the oldest item and sweep failures, and assign unresolved cases to a reviewer. Unknown outcomes have no automatic release deadline. A future provider integration must resolve them from independently verified evidence. Preserve the hold while that evidence is unavailable. Internal reconciliation counts awaiting, processing, and unknown withdrawals as pending holds.

## Deployment and compatibility

Local deployments can use the guarded in-process simulator or the opt-in external HTTP simulator. New withdrawals return 503 when neither is configured, including in production mode. Reads, replays, and safe cancellations remain available. The sweep can clean up pre-dispatch holds while new requests are disabled.

V15 adds the phase, deadlines, timestamps, and constraints. It backfills pre-V15 pending withdrawals as undispatched with a deadline 15 minutes after creation. The prior adapter performed no external dispatch. If a private deployment added one, establish actual dispatch state before applying the backfill. Apply V15 and reapply the [runtime grants](database-runtime-roles.md) before starting the new code. Coordinate deployment so older instances cannot insert withdrawals without lifecycle state.

Defaults are 15 minutes for reservation, 30 minutes for processing, and 30 seconds between sweeps, with a batch size of 100. Changes to timeouts apply when deadlines are created. Stored deadlines remain authoritative. The sweep never calls a provider or marks a withdrawal successful.

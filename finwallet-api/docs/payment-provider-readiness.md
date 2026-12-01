# Provider confirmation and settlement

FinWallet stores the immutable provider ID, merchant account, transaction reference, amount in minor units, currency, and direction on each funding instruction. A confirmation also includes the provider event ID, event timestamp, verification status, and outcome. The existing simulator uses the same confirmation contract. Its synthetic event ID and event timestamp are stable across retries.

## Trust boundary

The settlement service accepts provider-specific evidence through an internal entry point. It chooses the registered verifier from the stored instruction. Only that adapter can return a verified confirmation. A future adapter must verify the provider's signature over the original payload or retrieve evidence through an authenticated provider API. Raw webhooks, caller-supplied verification flags, and transport errors carry no settlement authority. Feature 15 registers a simulator-only signed HTTP callback when enabled in explicit local mode.

Verification runs outside the wallet transaction. The service rejects calls from an ambient transaction so verification cannot run while a caller holds wallet locks. After verification, settlement starts a READ COMMITTED transaction, takes the wallet lock, rereads the instruction and lifecycle, and compares identity, amount, currency, direction, and merchant. Confirmations dated before instruction creation or more than five minutes ahead of the database clock are rejected. External withdrawal evidence also must date from the dispatch claim or later. Adapters must account for the provider's clock precision.

The token-protected local simulator endpoint still accepts SUCCESS, FAILURE, and TIMEOUT. It can combine a local simulator dispatch and terminal posting in one transaction because the simulator creates no external side effects. External evidence must refer to a withdrawal with a committed dispatch claim. Simulator TIMEOUT is a local observation that can enter withdrawal review. Provider verification failure leaves the withdrawal unchanged, and the existing deadline can escalate it.

## Event delivery and financial effects

| Evidence or delivery | Behavior |
| --- | --- |
| First verified definitive outcome for an eligible operation | Store an APPLIED receipt, settle, update the wallet and reservation, and append successful journal legs in one transaction. |
| Exact redelivery of an applied or acknowledged event | Return the current funding response. No second posting or release. |
| Same provider event ID with different details or another operation | Reject the conflict. The first receipt remains authoritative. |
| New event ID with the same terminal outcome | Acknowledge without changing balances. |
| Verified nonfinal evidence | Record an acknowledgement. It cannot release a hold, refresh a deadline, downgrade review, or reverse a terminal outcome. |
| New contradictory terminal event, or evidence for a cancelled or undispatched withdrawal | Record a conflict. The wallet, hold, and original outcome stay unchanged. An operator must investigate the conflict. |
| Unverified, malformed, or instruction-mismatched evidence | Reject it before it can bind an event ID or affect funds. |

V16 creates append-only funding provider receipts keyed by provider and event ID. The receipt stores normalized verification results and no raw provider payload. Verified conflicts are committed before they are reported to the caller. A failed financial write rolls back its receipt, so a redelivery can retry. The wallet lock, event uniqueness, and existing journal leg constraints together protect financial effects under concurrent delivery. The current reconciliation report still checks local balances, holds, journal legs, and the simulated settlement account. It cannot establish what happened in an external provider's books.

## Deployment

Pause funding writers, apply V16, reapply the restricted runtime grants, and deploy the updated application. V16 backfills previously resolved simulator events from their operation records. The customer funding and guarded simulator wire contracts are unchanged.

Before a real integration, add a provider-specific verifier, immutable instruction provisioning, and authenticated delivery or polling. Confirm how event IDs are scoped and what constitutes irrevocable failure. Set up conflict monitoring and provider statement reconciliation. Provider evidence cannot reverse a previously applied terminal outcome. Any correction needs a separate reviewed operation.

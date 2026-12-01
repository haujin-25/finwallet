# Monetary API contract

FinWallet supports MYR. One ringgit equals 100 sen. All financial amounts are whole sen. Wallet, ledger, transfer, funding, and linked refund amounts use Java `long` and PostgreSQL `BIGINT`. The contract applies to public wallet balances, wallet activity, transfers and transfer history (including reversals), deposits, withdrawals, refunds, and administrator wallet and refund views.

## Public JSON

| Range | Canonical representation | Example |
| --- | --- | --- |
| 0 through 9,007,199,254,740,991 sen | JSON integer number | `{"amount":9007199254740991}` |
| 9,007,199,254,740,992 through 9,223,372,036,854,775,807 sen | JSON decimal string | `{"amount":"9007199254740992"}` |

Request amounts must be positive. A wallet balance, reserved balance, or available balance may be zero. Reserved balance is between zero and posted balance, and available balance is posted minus reserved. Amounts on outgoing activity, reversals, and refunds are positive magnitudes. Read the direction and status fields to determine presentation. Pending and failed rows describe intended movements. Completed rows represent posted movements.

Unsafe numeric tokens, fractional tokens, exponent notation, malformed decimal strings, and amounts above signed BIGINT return HTTP 400 for customer amount requests. A string must contain only decimal digits, start with a nonzero digit, and be above the safe numeric range. Missing or null required amounts and nonpositive values also return HTTP 400. Existing transfer policies, wallet available-funds checks, reservation rules and cumulative refund limits still apply. A request can fail a business rule even when its amount representation is valid. An idempotency key still identifies the same exact amount and intent. To retry a historical high-value request, retain the key and amount and send the amount as a decimal string.

Web, React Native, and Flutter clients can parse the ordinary JSON numbers exactly. For strings, use `BigInt` or another exact integer type. Avoid converting the string branch to a floating-point number for arithmetic or display. The frontend BFF uses the JSON.parse reviver source-token feature (supported from the verified project minimum of Node 22.12.0) before accepting numeric amounts, and treats an invalid row or inconsistent wallet as an upstream error. It keeps the last confirmed response when a background refresh fails. Display formatting uses integer quotient and remainder.

## Why the range is split

A number-only API capped at 2^53−1 would either hide legitimate balances and activity or require a lower wallet cap. Lowering the wallet cap could prevent crediting a late confirmation for an obligation already accepted. An all-string API would be exact but would change every ordinary response. Using numbers in the safe range and strings above it preserves ordinary JSON and represents the entire existing range exactly. Clients that assumed all monetary properties were numbers must handle the string branch for high values.

## Settlement, storage and aggregates

There is no new wallet or transaction business cap. The physical maximum for one posted wallet balance or individual amount remains 9,223,372,036,854,775,807 sen. Existing checked addition and wallet constraints still enforce that boundary. A credit that would exceed the physical limit remains an existing operational case requiring investigation. The wire contract neither reduces the available headroom nor guarantees future credit headroom. Pending deposits, dispatched withdrawals, refunds, reversals, and late confirmations continue to use their existing integer terms. Provider evidence and signed simulator messages retain the internal Java-to-Java integer contract.

PostgreSQL sums of BIGINT values produce NUMERIC. Reconciliation, daily risk totals, and cumulative refund checks use exact aggregate arithmetic, which can exceed an individual wallet's range. Reconciliation discrepancy details carry exact totals as text. Report counters are counts, and identifiers are outside the monetary contract.

No schema migration, balance update, or historical rewrite is required. Existing rows serialize from their exact stored values.

# Architecture

FinWallet runs as one Spring Boot application backed by PostgreSQL. Modules organize responsibilities inside a shared process and database. This keeps consistency-sensitive changes inside a single transaction and makes local development simple. Modules share a deployment lifecycle and compete for the same database resources.

```mermaid
flowchart LR
    Client[HTTP client] --> Security[Spring Security]
    Security --> MVC[Spring MVC controller and DTOs]
    MVC --> Service[Spring service and transaction proxy]
    Service --> Repo[Spring Data JPA or JDBC repository]
    Repo --> DB[(PostgreSQL)]
    Flyway[Flyway at startup] --> DB
    Service --> Simulator[Simulated funding provider]
```

Spring discovers controllers, services, and configuration during context startup. Constructor injection makes dependencies explicit. Spring Data creates repository implementations, while read models such as the funding journal and audit logs use parameterized SQL. Controllers parse HTTP and validate DTOs. Services select transaction boundaries and enforce state transitions. Repositories concentrate query and locking details. DTO projections avoid serializing persistence entities and make response fields explicit.

## Module interactions

| Module | Responsibility and collaboration |
| --- | --- |
| User and auth | Register, canonicalize email, hash passwords, issue tokens. Registration calls wallet creation inside its transaction. |
| Common security | Authenticate bearer tokens against the live user record and enforce endpoint roles. The dev route uses a scoped separate chain. |
| Wallet | Create and read wallet state, expose a shared locking query, and assemble wallet activity. |
| Transfer | Resolve sender and recipient, lock both wallets, post balances and transfer ledger, query history, and support trusted reversals. |
| Funding | Store pending intents and reservations, check simulator outcomes, post customer and settlement legs. |
| Admin and reconciliation | Lock wallets for status transitions, commit audit rows, and query financial invariants from one snapshot. |

## Protected write request

```mermaid
sequenceDiagram
    participant C as Client
    participant F as JWT filter
    participant R as Controller
    participant P as Service proxy
    participant D as PostgreSQL
    C->>F: Bearer JWT and transfer payload
    F->>D: Read current account and role
    F->>R: Authenticated principal
    R->>P: Validated DTO and sender ID
    P->>D: Begin transaction and lock wallets
    P->>D: Insert transfer, journal and audit event, update balances
    P->>D: Commit
    P-->>R: Receipt DTO
    R-->>C: HTTP 201
```

The [JWT filter](../src/main/java/finwallet_api/common/security/JwtAuthenticationFilter.java) runs before username/password authentication in the [customer chain](../src/main/java/finwallet_api/common/security/SecurityConfig.java). It verifies signed claims, finds the current user by subject, checks identity and active status, then populates the request security context. Security entry points handle rejected auth before MVC. The [controller advice](../src/main/java/finwallet_api/common/exception/GlobalExceptionHandler.java) maps validation and domain exceptions to HTTP responses and sanitizes recognized persistence failures.

## Transaction boundaries

- Registration and transfer posting use service transactions with the default isolation, typically PostgreSQL READ COMMITTED. Wallet creation joins the registration transaction.
- Funding creation uses READ COMMITTED. Funding settlement, trusted reversal, and admin status writes explicitly use READ COMMITTED with `REQUIRES_NEW` for a fresh transaction. Trusted callers should avoid holding locks on the target wallets when calling these methods.
- Success audit and funding journal writes require a caller transaction (`MANDATORY`). Transfer history runs at REPEATABLE READ so its content and count use one snapshot. Reconciliation uses a fresh read-only REPEATABLE READ transaction across its checks. Wallet activity is read-only and returns a lookahead page.
- Proxy advice applies at a Spring-managed call boundary. Direct Java calls to an unproxied object and self-invocation do not activate a new annotation-defined transaction.

[Transfer service](../src/main/java/finwallet_api/transfer/service/TransferService.java) · [Funding settlement](../src/main/java/finwallet_api/funding/service/FundingSettlementService.java) · [Reconciliation service](../src/main/java/finwallet_api/reconciliation/service/LedgerReconciliationService.java)

## Central audit events

V11 adds `audit_events` for financial and security activity. The ledger records debits and credits used to reconcile balances. Transfer history provides customer receipts, risk alerts record policy signals, and `admin_audit_logs` retains wallet administration commands and operator reasons. A general audit event records who acted, the operation and outcome, and its request context.

New customer transfers insert the success event after posting inside the same PostgreSQL transaction as balances, the transfer, ledger entries, and risk alerts. A failed commit rolls back all these writes. Wallet freeze and unfreeze events commit with the status change and existing administrative audit row. No-change commands continue to appear in the administrative log. Successful authentication inserts its audit event before the login transaction commits and before the token is returned. An audit insert failure on these paths fails the operation.

The transfer idempotency lookup runs under the sender lock. A replay returns the original response without posting another event. A partial unique index enforces one successful audit row per transfer reference, including under concurrency. Existing transfers are left as recorded and their replays do not backfill audit events.

At the HTTP boundary, login failures and domain-level transfer rejections are recorded after the service transaction unwinds. Spring Security handlers and MVC advice sample authorization denials. Each process records at most one per minute in each of four buckets, split by admin versus other routes and missing authentication versus insufficient authority. Each of these writes runs synchronously in a separate `REQUIRES_NEW` transaction. A failed independent write logs a sanitized diagnostic and preserves the original error response. Database outages, process termination before the independent commit, or loss of commit acknowledgement can leave audit delivery missing or uncertain. There is no persistent retry queue.

[Audit service](../src/main/java/finwallet_api/audit/service/AuditService.java) · [V11 migration](../src/main/resources/db/migration/V11__create_audit_events.sql)

## Refresh session lifecycle

V12 adds `refresh_sessions` and `refresh_tokens`. The family row links a device login to the user and holds issuance, absolute expiry, revocation, and last-rotation timestamps. The token rows contain unique SHA-256 digests, issuance time, and a consumed timestamp. A partial unique index permits one unconsumed token per family. Expiry and revocation apply to all tokens in the family. Deleting a user cascades to their refresh credentials. General audit records remain available.

Login creates the family and its first token in the login transaction. Refresh acquires a PostgreSQL lock on the family row, reads token state in a second statement at READ COMMITTED, and atomically consumes the token, inserts its replacement, and writes the success audit event. The second statement sees rotations that committed while the request waited. Different device families use different locks. Logout uses the same family lock and commits its audit event with revocation.

A reused token from a still-active family causes revocation instead of issuance. The refresh service returns a result so its transaction commits before the controller sends a generic 401. The reuse event is written independently after commit. This keeps a failed audit write from undoing revocation, but a database outage or process crash can leave the reuse event missing. Generic refresh failures use the same best-effort audit path. Neither failure type stores user-supplied values.

Consumed hashes are retained until the family expires, then for seven more days. An application job runs once a minute and purges up to 1,000 eligible families per run, including their token rows. It skips rows another transaction has locked. Expired sessions are rejected even if cleanup is delayed. Apply V12 through Flyway alongside the updated application. No credential backfill is required. Instances with the older audit reader should be retired before enabling the new event-producing endpoints.

## Authentication rate limiting

The security filter checks client IP budgets before JWT or login body handling. After login validation, the controller checks the IP/account pair and takes an account attempt reservation before calling the authentication service. BCrypt runs for admitted attempts only. An invalid credential result converts the reservation to a failure. Other outcomes release it. Pending reservations count against the failure budget so concurrent requests cannot all verify credentials before the threshold is updated.

Redis Lua scripts update counters and TTLs atomically. Keys start with `finwallet:<namespace>:auth:rl:v1:`. IP and pair counters append a policy name and HMAC digest. Account state uses `account:{<digest>}:failures` and `account:{<digest>}:pending`, with a common hash tag for the two keys. Windows start with the first qualifying event. Pending reservations expire after 30 seconds, and the full failure threshold starts the configured account throttle. Blocked requests leave counter deadlines intact. The Redis deployment holds no credential or wallet data.

Redis errors open a two-second cooldown before a probe. A bounded, synchronized local limiter enforces half the healthy per-key limits, rounded down with a minimum of one and a cap of 64. It keeps at most 4,096 keys and temporarily blocks new keys if all entries are in use. Local and Redis counters are independent, and an attempt whose Redis completion is lost can leave a reservation until its lease expires. Recovery resumes Redis enforcement. Wallet, transfer, ledger, logout, and reconciliation paths do not use the limiter.

A 429 can record a centralized `ACCESS_DENIED` event for `AUTH_API`, with a fixed reason such as `RATE_LOGIN_IP`. A category-wide Redis counter permits one event per minute across replicas. During an outage, sampling is local to each instance. The existing independent audit transaction preserves the original response on audit failure. No database migration is required.

## Password recovery

V13 creates `password_reset_tokens` with a unique 32-byte SHA-256 digest, user ID, creation and expiration timestamps, and consumption time. Reset tokens use 256 bits from the same secure generator as refresh credentials. An indexed cleanup job deletes up to 1,000 tokens each minute once their expiry is 24 hours in the past. Deleting a user also deletes their token rows.

Forgot-password applies the existing Redis limiter with separate IP and HMAC account budgets. For admitted addresses, it records the request without an account identifier and queues the same task regardless of account state. A two-worker executor has space for 64 queued jobs. A worker looks up an active user and commits the digest before SMTP runs. The queue is in memory. Saturation or a process restart can drop work, and SMTP failure leaves the digest to expire. The public acknowledgement is independent of delivery. Users may request a fresh link within their rate limits.

Reset first checks eligibility and computes the BCrypt hash outside the write transaction. Inside the transaction it locks the user row, checks the active state again, and conditionally consumes the token. The password and credential-version update, invalidation of outstanding reset tokens, refresh-session revocation, and completion audit events commit together. The JWT filter compares the token version to the current account version on every authenticated request. Login rechecks the verified credential under a conflicting user lock before issuing a session. A concurrent refresh can finish before recovery commits, but recovery revokes the resulting refresh family as part of the reset.

Apply V13 through Flyway with the updated application. It extends the audit constraint for the new event types. Retire older audit readers before requests start writing the new types.

## Withdrawal state and expiry

Withdrawal reservation and the awaiting-dispatch phase commit together. Dispatch, settlement, cancellation, expiry, and wallet freeze use the same wallet lock. An expired undispatched withdrawal can release funds. A dispatched timeout enters the review queue with its hold intact. [Withdrawal lifecycle and transition table](withdrawal-lifecycle.md)

## Verified provider evidence

The registered verifier runs outside wallet write transactions. Settlement rereads the funding instruction under the wallet lock and commits its provider event receipt with the financial effects. [Provider readiness and replay rules](payment-provider-readiness.md)

## External simulator

The backend dispatch worker and standalone gateway exchange HTTP messages. Each persists its own retry state. Signed evidence enters the existing funding settlement service. [Gateway delivery and trust boundaries](external-gateway-simulator.md)

## Linked refunds

Refunds reuse funding operations, wallet locking, verified settlement, provider receipts, and the existing journal. FinWallet and the gateway enforce the cumulative cap independently. [Refund state and recovery](refunds.md)

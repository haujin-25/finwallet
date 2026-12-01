# Security design

## Passwords and bearer authentication

Registration hashes passwords using Spring Security’s BCrypt encoder. BCrypt generates a salt and performs deliberately expensive verification, which slows offline guessing if hashes leak. Login checks the stored hash and current account status. Hashes are absent from responses. Keep passwords out of examples, request logs, source control, and shell history.

[JJWT](../src/main/java/finwallet_api/common/security/JwtService.java) signs an email subject, user ID and timestamps using a HMAC key derived from the configured secret bytes. The parser verifies signatures with the expected algorithm for that key and requires expiry and subject. JWT payloads are readable by their holder. Keep private information out of claims and use HTTPS when traffic leaves loopback. The default lifetime is 900 seconds. Rotating the secret invalidates earlier tokens.

The [JWT filter](../src/main/java/finwallet_api/common/security/JwtAuthenticationFilter.java) loads the current user by signed subject, requires ACTIVE state and checks the signed user ID when present. Authorities come from the database. The default chain is stateless and disables CSRF for bearer-based API calls. Admin requests require ROLE_ADMIN at both controller routing and service method enforcement. Registration ignores supplied role fields. V9 grants ROLE_USER by default. Role provisioning is an authorized operator task without a public role-management route.

## Ownership and development funding

Customer wallet, activity, history and funding reads derive the caller from the security principal. Funding lookup also scopes the reference to that wallet. Profile lookup also requires the owner’s authenticated user ID and email. Other and unknown email addresses share the same 404 response.

The dev security chain matches the settlement route before the normal JWT chain. Registration of the development route requires local deployment mode, an explicit loopback bind address, the enabled flag, and strictly local/test active profiles. The route rejects recognized forwarding headers and nonlocal hosts. Keep it blocked at the proxy even when the proxy shares the application host. A direct loopback request and a separate `X-Dev-Funding-Token` are mandatory. The secret comparison uses `MessageDigest.isEqual`, and configured tokens shorter than 32 characters are rejected. The token can settle any funding reference in the attached database, so keep it out of browser code, logs, repos, proxies, tunnels, and production. Bind to loopback and disable forwarded headers for local runs. [Development security](../src/main/java/finwallet_api/funding/dev/DevFundingSecurityConfig.java)

## Operational limits

Current code has no administrative MFA or provider webhook verification. Production would need secret rotation, TLS, controlled admin provisioning, edge traffic controls, restricted database grants, and redacted observability.

[Security configuration](../src/main/java/finwallet_api/common/security/SecurityConfig.java) · [Administrative security](administrative-security.md) · [Configuration](02-configuration.md)

## Security audit events

| Event type | Outcome | Resource |
| --- | --- | --- |
| `LOGIN` | `SUCCESS` or `FAILURE` | Account ID on success |
| `TRANSFER` | `SUCCESS` or `DENIED` | Posted transfer reference on success |
| `WALLET_FREEZE`, `WALLET_UNFREEZE` | `SUCCESS` | Wallet ID for an applied change |
| `ACCESS_DENIED` | `DENIED` | Fixed API category for HTTP authentication and authorization denials |
| `REFRESH` | `SUCCESS` or `FAILURE` | Session ID on success |
| `LOGOUT` | `SUCCESS` | Session ID for a newly revoked session |
| `REFRESH_REUSE` | `DENIED` | Session ID for a family revoked because a consumed token was presented |

Each HTTP request gets a server-generated UUID returned in `X-Request-ID` and stored with its audit events. The server ignores incoming request IDs. Calls outside HTTP get a generated ID for the event. Actor IDs come from verified identities and are absent for failed logins and anonymous denials. The JSONB metadata contains only an allowlisted reason code where applicable. It excludes credentials, tokens, headers, emails, descriptions, administrator notes, and idempotency keys.

Only administrators can read events through `GET /api/admin/audit-events`. Filters support event and resource types, exact resource ID, and an inclusive `from` and exclusive `to` timestamp. Both bounds accept ISO 8601 timestamps with offsets. Results use descending database timestamps and event IDs. Offset pagination can shift as new events arrive.

Actor and resource IDs are historical identifiers without foreign keys. Audit rows survive deletion of their associated records. The application exposes no update, delete, or automatic expiration. Deployment owners must define a retention period and handle archival or purging through restricted database access. Database roles with write privileges can still alter events. Independent writes have no outage replay, and request validation errors, internal reversals, and funding postings are outside the general audit stream. Funding route security denials are covered when the development route is enabled.

[Audit endpoint](../src/main/java/finwallet_api/audit/controller/AuditEventController.java) · [Transaction guarantees](04-architecture.md#central-audit-events)

## Refresh cookies and browser requests

Login creates a separate refresh family for each device session. The refresh credential is generated from 256 random bits, then stored as a SHA-256 digest. The opaque value travels only in a cookie. Use HTTPS and exclude cookie and Set-Cookie headers from application, proxy, or tracing logs. The browser cookie is HttpOnly, Secure by default, and SameSite=Strict. The insecure opt-in applies only when both host and connection peer are loopback on HTTP. Keep the opt-in disabled with a reverse proxy.

Refresh and logout require the custom header `X-FinWallet-CSRF: 1`. Browsers need CORS permission to send this header cross-origin, and the API grants none. Login, refresh, and logout also reject a browser Origin that differs from the request origin. Requests without an Origin, such as curl or a server-side client, may use the endpoints. A browser deployment should serve the frontend and API on the same origin. With a reverse proxy, preserve the public host and port and use HTTPS to the backend for the existing origin check. The limiter reads only explicitly trusted proxy IP headers. Bearer API routes continue to authenticate using the Authorization header.

A refresh session lasts at most seven days from login. Rotation never extends that deadline. Logout and replay revoke only the matching family and have no access-JWT denylist. Previously issued JWTs can remain valid for up to 15 minutes, subject to existing live account-status and role checks. Refresh rejects inactive accounts. Logout still works with their cookies. A status change alone does not revoke stored refresh sessions, so a reactivated account can resume a session that remains valid. There is no logout-all endpoint.

Serialize refresh requests per session and avoid blindly retrying one whose result was lost. A duplicate use can revoke the newly rotated token before the client uses it. When that happens, the client must sign in again. SameSite and the request checks mitigate cross-origin CSRF. Script execution on the application's own origin can still make authenticated requests.

## Brute-force protection and proxy trust

Login uses the same rate-limit normalization and external error for wrong passwords and unknown accounts. Unknown accounts run a dummy BCrypt check at the configured cost. Correct credentials on suspended or closed accounts retain their existing response and do not count as credential failures. A successful login releases its reservation. It does not clear failures created by other requests.

Leave `FINWALLET_TRUSTED_PROXIES` empty for a directly connected backend. When configured, the limiter accepts a single `X-Forwarded-For` header from an explicitly listed direct peer and walks from right to left to find the first untrusted address. Configure the edge proxy to strip client-supplied forwarding headers and populate the chain from observed connections. Keep `SERVER_FORWARD_HEADERS_STRATEGY=none` to preserve the socket peer. The limiter ignores the standard `Forwarded` header and falls back to the socket peer for invalid chains.

Shared NAT users share an IP budget. Tune limits for legitimate traffic before deployment. An attacker can temporarily throttle a known identifier, and a distributed attack can still spread across IPs and account identifiers. The 30-second reservation lease can expire before an unusually slow verification completes. Redis eviction, restarts, and outages can reset or split budgets. Local fallback bounds work on individual replicas and provides no distributed guarantee. Use edge throttling, monitoring, and appropriate Redis capacity and eviction policies in production.

## Password reset and account recovery

Only active accounts can receive or redeem reset links. Unknown, suspended, and closed accounts receive the same forgot-password acknowledgement. Rate limits apply before account lookup and silently suppress excess forgot requests. The asynchronous lookup and SMTP send keep account-dependent work off the response path. Mailbox access remains the recovery proof.

Links use the configured frontend origin and put the reset credential in the URL fragment, which the browser does not send in HTTP requests. Disable analytics and third-party scripts on the recovery page and remove the fragment once read. Submit the token only in the reset request body. Keep reset bodies, mail content, password hashes, and secrets out of proxy, request, and diagnostic logs. Mailpit is for loopback development.

A completed reset revokes all refresh sessions and increments the credential version checked by the JWT filter. Earlier access JWTs fail subsequent authentication once the reset commits. Requests authenticated before commit can finish. Tokens issued before V14 are treated as version zero and work only until that account resets its password. Deploy all JWT-verifying instances with V14 support before relying on immediate invalidation. A request is audited without identifying the account or recording delivery; invalid token attempts are anonymous. Successful reset and session revocation audits contain the verified user ID and commit with the reset. SMTP success confirms handoff to the mail server and cannot guarantee inbox delivery. There is no durable mail queue or automatic retry.

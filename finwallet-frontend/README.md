# FinWallet Frontend

FinWallet is a full-stack digital wallet application designed to demonstrate modern fintech software engineering practices.

This repository contains the frontend application, which provides the user interface for interacting with the FinWallet backend.

## Technology Stack

- **React** — Component-based user interface
- **TypeScript** — Type-safe frontend development
- **Vite** — Development server and build tooling
- **Java Spring Boot** — Backend REST API
- **PostgreSQL** — Backend database
- **JWT** — Authentication and protected API requests

## Features

The frontend is intended to support:

- User registration and login
- JWT-based authentication
- Wallet balance dashboard
- Money transfers between users
- Transaction history
- Deposit and withdrawal interfaces

_Feature availability depends on the current implementation._

## Project Structure

The frontend is organized around reusable React components, pages, and API integrations. Refer to the source directory for the current structure.

## Getting Started

### Prerequisites

- Node.js 22.12.0 or newer with JSON source-token support. Prefer an LTS release.
- Bun (the repository uses `bun.lock`)
- FinWallet backend running locally

### 1. Install dependencies

```bash
bun install
```

### 2. Connect to the Docker Compose backend

In the frontend directory, add these settings to the ignored `.env.local` file.

```dotenv
VITE_USE_MOCK_API=false
FINWALLET_API_BASE_URL=https://127.0.0.1:8443/api
```

Start the backend and export its **public** certificate.

```bash
cd ../finwallet-api
docker compose up -d --wait
node -e "require('node:fs').mkdirSync('target', { recursive: true })"
docker compose cp backend:/trust/backend.pem target/compose-backend.pem
cd ../finwallet-frontend
```

### 3. Start the development server

From the frontend directory, run:

```bash
bun run dev:local
```

The launcher defaults to the Compose public certificate exported above and passes it to Node before Vite starts. It uses an existing `NODE_EXTRA_CA_CERTS` path if one is set, and preserves an API URL supplied in the environment or `.env.local`. The same script also works as `npm run dev:local`.

Open the local URL displayed in the terminal. If Compose regenerates its certificate, export the new copy and restart the dev server. For the standard Vite workflow, use `bun run dev`.

Registration, login, and wallet reads use same-origin TanStack Start server functions. Node calls Spring over HTTPS and sends the bearer token from the frontend's HttpOnly session cookie. No Spring CORS change or macOS Keychain import is needed for this flow. `VITE_API_BASE_URL` belongs to the legacy browser client.

If you need to open the backend directly in a macOS browser, import only the exported `compose-backend.pem` into your login keychain using Keychain Access. Inspect its SHA-256 fingerprint with `openssl x509 -in ../finwallet-api/target/compose-backend.pem -noout -fingerprint -sha256` before trusting it for SSL. Remove the trust entry when the certificate is replaced or no longer needed.

For a separately launched HTTP backend, set `FINWALLET_API_BASE_URL=http://localhost:8080/api` in the dev process environment and use `bun run dev`.

### 4. Configure tests, CI, and production

| Variable | Scope | Contract |
| --- | --- | --- |
| `VITE_USE_MOCK_API` | Public, embedded by Vite | Unset or `false` selects live mode. `true` is accepted only in development and isolated tests. Values are case-sensitive. |
| `VITE_API_BASE_URL` | Public, embedded by Vite | Optional legacy browser API URL. Live Spring calls use the server setting below. Leave it unset unless using that client. |
| `FINWALLET_API_BASE_URL` | TanStack Start server runtime | Required for live mode. Use an absolute HTTPS URL such as `https://api.example.test/api` in production. Explicit loopback HTTP is supported during native development. |
| `NODE_EXTRA_CA_CERTS` | Node process startup | Optional override for the local public certificate supplied by `dev:local`. |

API URLs must omit embedded credentials, query parameters, and fragments. Vite uses the shell environment first, then mode-specific files, then `.env.local` and `.env`. Keep developer overrides in the ignored `.env.local`. `VITE_*` settings are visible in the browser and must contain only public configuration.

For intentional mock development, run `VITE_USE_MOCK_API=true bun run dev`. Mock development requires no Spring upstream. Run `bun run test` for isolated Vitest checks. Vitest skips environment files. API tests use stubbed settings and mocked Spring requests.

The frontend CI job pins Bun 1.4.4 and Node 22.23.5. From a clean checkout, run `CI_DIAGNOSTICS_DIR="$(mktemp -d)" bash scripts/ci/frontend.sh` to reproduce the frozen install, zero-warning lint, type checking, Vitest evidence checks and compiled Node release checks. The build succeeds without a runtime upstream and rejects invalid public settings and an enabled mock flag. `bun run build:dev` still produces a release artifact with the same restrictions. [Frontend CI verification](../finwallet-api/docs/feature-18-3-frontend-ci-verification.md)

For the current single-process BFF deployment, build with `NITRO_PRESET=node-server bun run build` and start the artifact with `node .output/server/index.mjs`. The generic build also checks the default Worker bundle. The process-local session store is intended for one long-lived Node server. To verify this compiled artifact against a disposable backend over HTTPS in Firefox, see the [deployment smoke guide](../finwallet-api/docs/feature-18-6-deployment-smoke-verification.md).

Set `FINWALLET_API_BASE_URL` in the deployed server environment or the deployment platform’s runtime bindings. The first application request validates it and fails with HTTP 500 and an `INVALID_RELEASE_CONFIGURATION` diagnostic if it is missing or invalid. The browser receives a generic server error. The deployed frontend must also be served over HTTPS for the Secure session cookie. Update public settings by rebuilding and runtime settings by updating the deployed environment.

## Backend Integration

The live monetary API uses JSON integers through the JavaScript safe limit and decimal strings above it. The BFF verifies numeric source tokens and rejects invalid responses without guessing an amount. The browser formats amounts using exact integer arithmetic. The legacy demo retains its number-only models. [Monetary API contract](../finwallet-api/docs/monetary-contract.md)

The live Transactions page reads the authenticated wallet activity API. Use the transaction type filter to browse the complete history by type and **Refresh** to check for new activity, including deposits made through the backend funding script. Pending and failed amounts are displayed without a credit or debit sign.

The live wallet and activity views use session-scoped TanStack Query caches. Navigation still checks the session. Background and manual refreshes fetch the affected financial resource directly. Visible activity containing pending rows polls about five seconds after the previous request settles. Polling stops when those rows are terminal or the view unmounts. Hidden tabs skip background polls and stale queries refresh on focus or visibility restoration. Manual refresh joins an existing request for the same page and filter. A failed refresh retains the last confirmed data with a notice. Authentication and permission failures hide protected data.

A confirmed transfer discards requests that may contain older wallet and activity snapshots and invalidates only that session’s data. Observing a pending row become terminal invalidates that session’s wallet. Cancellation prevents a late browser result from updating the cache. Spring may already be processing the aborted read, and financial mutations are never replayed automatically.

The frontend communicates with the FinWallet Spring Boot backend through REST APIs.

The backend is responsible for:

- User authentication and authorization
- Wallet management
- Financial transactions
- Ledger accounting
- Data persistence and financial integrity

Refer to the backend repository's `README.md` and `docs/` directory for detailed technical documentation.

## Live session lifecycle

Spring login returns HTTP 200 with `{accessToken, tokenType, expiresIn}`, plus the refresh cookie. Refresh returns the same shape with a rotated cookie, or a generic HTTP 401 and a cleared cookie if the credential is invalid or reused. Logout is idempotent and returns HTTP 204 with a cleared cookie. Spring issues a bearer access JWT with a maximum lifetime of 15 minutes and a rotating refresh credential with an absolute family lifetime of up to seven days. Its `finwallet_refresh` cookie is HttpOnly, SameSite=Strict, scoped to `/api/auth`, and Secure except for explicitly configured native loopback HTTP. Refresh and logout are same-origin POST operations that require `X-FinWallet-CSRF: 1`. The BFF sends only Spring's recognized refresh credential to those endpoints. Browser requests still use TanStack Start's CSRF middleware.

The BFF keeps both Spring credentials in memory and sets only an opaque `finwallet_session` handle in a host-only HttpOnly, SameSite=Lax cookie. The cookie is Secure in production. A separate, non-bearer session version scopes protected queries and rejects reads or transfers from a stale tab. Browser auth changes clear the local cache and notify other tabs to reload where BroadcastChannel is supported. Existing pre-upgrade cookies require one new sign-in.

One session can have only one refresh in flight. The BFF renews when the access JWT expires and retries an eligible read once if it expired during that read. It never automatically replays a transfer. A user-directed retry keeps the original payload and key. Spring continues to verify every bearer, enforce account status and credential version, and revoke refresh families after password reset or detected token reuse.

A rejected refresh ends the BFF session. A lost or ambiguous refresh response is treated as temporarily unavailable. The BFF will not replay a potentially consumed credential, so the user may need to sign in again. Explicit rate-limit responses can be retried after a cooldown. Logout closes the local session, clears the cookie, and asks Spring to revoke the corresponding family. An upstream outage still permits local logout and the UI reports that backend revocation could not be confirmed. A refresh completing after logout or an account switch cannot reinstall credentials. In other clients, an already issued access JWT can remain valid until expiry unless Spring revokes access by credential version or account status.

The in-memory store is bounded to 4,096 active sessions per BFF process. Expired entries are discarded when accessed and during login. Deploy the live BFF as one long-lived process for this phase. Restarts or eviction require sign-in. Independent workers or instances do not share sessions or coordinate rotation. Durable multi-instance sessions require shared protected storage and distributed coordination. Simultaneous independent sign-ins in different tabs still share the browser cookie, and an overlapping logout response can clear a newer cookie. These browser races can require sign-in but cannot restore the old server session.

## Diagnostics

TanStack Start emits JSON diagnostics with an event, operation, application code, and timestamp. Server records also include a generated UUID, elapsed request time in milliseconds, and HTTP status when known. HTTP 5xx fallback responses include `X-Request-ID` for support. Inbound request IDs are ignored.

Server diagnostics are scoped to the current request. The server guard keeps raw framework error and warning arguments out of request logs. Application diagnostics contain no messages, stacks, URLs, headers, cookies, or financial payloads. Spring business errors keep their status and recognized public messages. Unrecognized messages use the generic fallback. Browser diagnostics use local developer console output in development only. FinWallet does not forward errors to preview telemetry.

Host-level logs outside the application request context remain managed by the deployment runtime.

## Development Principles

- Use TypeScript for maintainability and type safety.
- Keep UI components reusable.
- Separate API communication from presentation logic.
- Handle loading, error, and empty states appropriately.
- Never expose backend secrets or signing keys in frontend code.
- Treat backend responses as the authoritative source of financial data.

## Project Status

FinWallet is an actively developed fintech engineering portfolio project.

The application is intended for learning and demonstration, not production financial services.

Feature 18.7A patches frontend dependencies using Bun 1.4.4 and preserves the Node 22.23.5 runtime. Use the committed lockfile with `bun install --frozen-lockfile`. [Security remediation](../finwallet-api/docs/feature-18-7a-vulnerability-remediation.md)

See the [Feature 18 CI handover](../finwallet-api/docs/feature-18-8b-final-ci-cd-review.md) for clean frontend verification, browser smoke and hosted results.

For production BFF request IDs, upstream diagnostic links and the safe operational log contract, see the [Feature 19.2 verification report](../finwallet-api/docs/feature-19-2-logging-and-correlation-verification.md).

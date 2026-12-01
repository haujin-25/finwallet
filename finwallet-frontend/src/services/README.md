# Service layer

All data access goes through `services/api/*.service.ts`. UI code never imports from `services/mock`.

## Authentication

Live requests use the server-only `FINWALLET_API_BASE_URL`. Production requires an explicitly configured HTTPS upstream at runtime. For Compose and native setup, see the [frontend configuration guide](../../README.md#4-configure-tests-ci-and-production).

| Spring endpoint              | Request                                | Success                                          |
| ---------------------------- | -------------------------------------- | ------------------------------------------------ |
| POST /api/users/register     | JSON `{ fullName, email, password }`   | 201 with `{ id, email, fullName, status }`       |
| POST /api/auth/login         | JSON `{ email, password }`             | 200 with `{ accessToken, tokenType, expiresIn }` |
| GET /api/users/email/{email} | Bearer JWT and URL-encoded JWT subject | 200 with `{ id, email, fullName, status }`       |

Registration creates the account and prompts the user to sign in. TanStack Start holds Spring credentials server-side and issues an HttpOnly opaque cookie. It renews expired access credentials through Spring and calls Spring logout to revoke the refresh family. See the [live session lifecycle](../../README.md#live-session-lifecycle) for cookie, retry and deployment details.

Spring auth failures return plain text for controller errors and JSON for security filter errors. Duplicate registration returns 409, invalid credentials return 401, and suspended or closed accounts return 403.

## Wallet overview

Live `/overview` calls the Start wallet server function, which takes no wallet or user parameters. It reads the existing HttpOnly session cookie and forwards its JWT to Spring's `GET /api/wallets/me` as a Bearer credential. Spring selects the wallet from its authenticated principal. Start returns the wallet DTO with a `Cache-Control: no-store` response. The available balance is displayed in MYR from the backend's integer sen value.

The simulated money features are available in demo mode (`VITE_USE_MOCK_API=true`). Demo state is stored locally and demo credentials are tab-scoped.

Money is always integer minor units (sen). Balances, fees and transaction outcomes are decided
by the backend (or the mock backend in `mock/mock-rules.ts`), never in components.

## Live transfers

`/transfer` reviews the recipient email, integer sen amount and optional description before POSTing to Spring's `/api/transfers`. Start uses the existing session cookie and forwards a bearer credential. The idempotency key is part of the JSON body. Spring returns `201` for a completed transfer and for a matching replay.

Before submitting, the browser saves the reviewed fields and UUID in tab-scoped session storage under the signed-in account. An interrupted transfer can be retried with identical details after navigating away, reloading or signing in again in the same tab. The browser keeps the saved request until a receipt arrives or the initial request receives a definitive rejection that does not require signing in again. Session storage is scoped to the original tab. The API exposes account transfer history but has no lookup by idempotency key, so the client uses a matching POST replay to recover a receipt. A confirmed receipt triggers a wallet refetch.

## Wallet activity

Live `/transactions` reads Spring's `GET /api/wallets/me/activity` through a Start server function. Requests send a zero-based page, page size, and optional operation type or transfer direction filter. Spring scopes the response to the bearer principal. The page contains transfers, reversals, deposits, withdrawals and refunds, with `hasNext` for pagination. The BFF checks the session version and the client caches by account, session version, page, and filter. Confirmed transfers invalidate the relevant activity and wallet data.

## Legacy endpoint assumptions for later phases

| Method | Path                | Service                                        |
| ------ | ------------------- | ---------------------------------------------- |
| GET    | /wallets/me/balance | walletService.getMyBalance                     |
| GET    | /transfers          | transferService.list                           |
| GET    | /transfers/:id      | transferService.get                            |
| POST   | /payments/deposit   | paymentService.deposit (sends Idempotency-Key) |
| GET    | /payments/:id       | paymentService.get                             |
| GET    | /transactions       | transactionService.list                        |
| GET    | /transactions/:id   | transactionService.get                         |

Proposed additions the UI already uses (to add on the backend):

| Method  | Path                               | Why                                                  |
| ------- | ---------------------------------- | ---------------------------------------------------- |
| GET     | /wallets/me/summary?days=30        | Money in/out totals for the dashboard                |
| POST    | /auth/forgot-password              | Password reset email                                 |
| PATCH   | /users/me                          | Profile edits                                        |
| POST    | /users/me/password                 | Password change                                      |
| GET/PUT | /users/me/notification-preferences | Notification settings                                |

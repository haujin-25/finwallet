# FinWallet API

FinWallet is a fintech backend engineering portfolio project. It models a MYR wallet system where registered users can move test funds and engineers can trace the resulting balance changes through journals, history, and reconciliation.

## What works

- Registration creates one zero-balance wallet in the same database transaction. Login issues a signed access JWT and a refresh cookie. Refresh rotates the credential and logout revokes its session.
- Authenticated users can read their wallet, transfer integer sen, and view transfer history or broader wallet activity.
- Deposits and withdrawals create pending simulated funding operations. Trusted settlement posts the accounting entries. An opt-in local route and script support developer testing.
- Administrators can inspect wallets, freeze or unfreeze them, read audit history, and run read-only reconciliation.
- Trusted Java callers can reverse a completed transfer through a compensating posting. There is no public reversal endpoint.

## Stack and design

Java 21, Spring Boot 4.1.2, Spring MVC, Bean Validation, Spring Security, BCrypt, JJWT 0.12.6, Spring Data JPA/Hibernate, PostgreSQL, Flyway, and the Maven Wrapper. Controllers map HTTP requests to DTOs, services enforce business rules and transaction boundaries, and repositories persist or query data. PostgreSQL constraints and row locks complement application-level validation and idempotency.

## Docker Compose quick start

Run the backend, HTTP gateway simulator, two PostgreSQL instances and Redis together with Docker Compose. The [Compose guide](docs/docker-compose.md) covers secret generation, database roles, TLS, startup, the deposit and refund smoke test, and explicit resets. See [Docker build verification](docs/feature-18-5-docker-build-verification.md) to reproduce the image and build-context checks without starting the stack. For an isolated deployed API, BFF and browser run, see [deployment smoke verification](docs/feature-18-6-deployment-smoke-verification.md).

## Quick start

From `finwallet-api/`, install Java 21 and PostgreSQL, provision the local database, and configure `JWT_SECRET` and the datasource values using the [setup guide](docs/01-getting-started.md) and [.env.example](.env.example). Then run:

```sh
./mvnw spring-boot:run
curl -i http://localhost:8080/api/wallets/me
```

An unauthenticated `401` from that protected route confirms that HTTP and Spring Security are responding. For local cookie testing over HTTP, enable the loopback-only cookie option and follow the [session API walkthrough](docs/03-api-reference.md#refresh-and-logout-walkthrough). The setup guide walks through an authenticated check and a complete Alice-to-Bob transfer.

## Local Redis

Start a loopback Redis instance using Homebrew or Docker Compose.

```sh
# macOS
brew install redis
redis-server --bind 127.0.0.1 --save "" --appendonly no

# Docker
docker compose -f compose.redis.yml up -d redis
```

The backend defaults to Redis at `127.0.0.1:6379`. Set `REDIS_HOST` and `REDIS_PORT` for a different instance. For the real Redis integration tests, point `FINWALLET_TEST_REDIS_PORT` at a dedicated, unauthenticated loopback Redis instance because one test briefly pauses its commands. Run `FINWALLET_TEST_REDIS_PORT=6379 ./mvnw test` with the PostgreSQL test database configured. The standard suite uses the bounded fallback when Redis is unavailable. [Redis macOS guide](https://redis.io/docs/latest/install/install-redis/install-redis-on-mac-os/) · [Redis Docker guide](https://redis.io/docs/latest/operate/oss_and_stack/install/install-stack/docker/)

[Rate-limit configuration](docs/02-configuration.md#redis-and-authentication-limits) · [HTTP 429 example](docs/03-api-reference.md#authentication-rate-limits)

## Local password recovery

Start the optional Mailpit catcher with `docker compose -f compose.mailpit.yml up -d mailpit`. Spring defaults to SMTP at `127.0.0.1:1025`. Open the inbox at `http://127.0.0.1:8025`. Keep both ports on loopback. Use an active test account and follow the API walkthrough to request and redeem a link. The backend implements recovery endpoints. The frontend needs a reset page at the configured origin to use the email link directly. [Recovery walkthrough](docs/03-api-reference.md#password-recovery) · [SMTP configuration](docs/02-configuration.md#password-recovery-and-smtp) · [Mailpit Docker guide](https://mailpit.axllent.org/docs/install/docker/)

Production deployments should use separate migration and runtime database logins. [PostgreSQL role cutover](docs/database-runtime-roles.md)

## External payment gateway simulator

Feature 15 adds an optional second HTTP process with its own PostgreSQL database and signed webhook outbox. [Startup, configuration, and example flows](docs/external-gateway-simulator.md)

## Refunds and payout returns

Completed HTTP-simulator payments support linked, full or partial refunds through the existing funding ledger. [Eligibility, API, and recovery](docs/refunds.md)

## Handbook

| Guide | Topic |
| --- | --- |
| [01 Getting started](docs/01-getting-started.md) | macOS setup and the RM100-to-RM30 walkthrough |
| [02 Configuration](docs/02-configuration.md) | Environment, profiles, and secrets |
| [03 API reference](docs/03-api-reference.md) | All backend routes and wire contracts |
| [04 Architecture](docs/04-architecture.md) | Layers, Spring beans, request flow |
| [05 Database design](docs/05-database-design.md) | Tables, constraints, relationships, migrations |
| [06 Financial workflows](docs/06-financial-workflows.md) | Accounting, retry, locking, and settlement |
| [07 Security](docs/07-security.md) | Authentication, roles, and environment isolation |
| [08 Testing](docs/08-testing.md) | Unit and PostgreSQL integration suites |
| [09 Troubleshooting](docs/09-troubleshooting.md) | Startup, database, and API failures |
| [10 Engineering concepts](docs/10-engineering-concepts.md) | Study notes, exercises, and interview prompts |

## Project status

The backend is a local learning system. Funding uses a deterministic simulator. Real payment-provider integration, external reconciliation, and public reversal workflows are future work. The frontend lives in a separate repository. The API reference covers backend capabilities, including operations with no corresponding frontend page.

## Backend continuous integration

Run `bash scripts/ci/local-backend.sh` with Docker running to mirror the backend job using disposable services. See the [backend CI verification guide](docs/feature-18-2-backend-ci-verification.md) for isolated PostgreSQL and Redis setup, required Maven test evidence and local reproduction.

The required CI gate also assesses resolved Maven and Bun dependencies, the checkout and deployed image targets. See the [security and CI verification guide](docs/feature-18-7-security-and-ci-verification.md) for policy, local commands and outstanding findings.

Feature 18.7A records the patched frontend and remaining PostgreSQL and Redis security blockers. [Vulnerability remediation](docs/feature-18-7a-vulnerability-remediation.md)

Feature 18 CI engineering and hosted verification are complete. The image security gate still blocks release. See the [CI handover and reproduction guide](docs/feature-18-8b-final-ci-cd-review.md).

The [Feature 19.2 operations guide](docs/feature-19-2-logging-and-correlation-verification.md) documents safe request correlation, JSON diagnostics and Docker build-failure evidence.

For opt-in, loopback-only application metrics and health inspection, see the [Feature 19.3 management endpoint and verification guide](docs/feature-19-3-application-metrics-verification.md). Compose leaves both management listeners disabled unless explicitly configured and publishes neither port.

## Optional monitoring

The [monitoring setup and verification guide](docs/feature-19-6-monitoring-verification.md) covers the optional Prometheus and Grafana Compose overlay, local credentials and dashboard access.

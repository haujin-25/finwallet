# Local Docker Compose

Run these commands from `finwallet-api/`. Use Docker Engine with the Compose v2 plugin or Docker Desktop. The smoke test also needs Python 3 on the host.

## Configure and start

```sh
cp -n .env.example .env
```

Edit `.env` and replace the empty Compose secret values and the JWT placeholder. Generate an independent value with `openssl rand -hex 32` for each database password, TLS keystore password and gateway secret. Use `openssl rand -hex 64` for `JWT_SECRET`.

| Variables | Purpose |
| --- | --- |
| `BACKEND_POSTGRES_PASSWORD`, `GATEWAY_POSTGRES_PASSWORD` | PostgreSQL bootstrap administrator credentials |
| `BACKEND_MIGRATION_PASSWORD`, `GATEWAY_MIGRATION_PASSWORD` | Flyway and grant job credentials for the two database owners |
| `BACKEND_RUNTIME_PASSWORD`, `GATEWAY_RUNTIME_PASSWORD` | Restricted application credentials |
| `BACKEND_TLS_PASSWORD`, `GATEWAY_TLS_PASSWORD` | Passwords for the generated local PKCS#12 keystores |
| `JWT_SECRET` | Access token signing secret |
| `GATEWAY_API_SECRET`, `GATEWAY_WEBHOOK_SECRET` | Separate shared credentials for provider requests and webhook signatures |
| `FINWALLET_HOST_PORT` | Loopback HTTPS port, default `8443` |
| `GATEWAY_SCENARIO`, `GATEWAY_DELAY`, `GATEWAY_RETRY_BASE`, `GATEWAY_MAX_ATTEMPTS` | Simulator outcomes and delivery timing. Use `SUCCESS` for the smoke test. |
| `GATEWAY_MERCHANT` | Shared simulated merchant ID, default `FINWALLET_DEMO` |
| `REDIS_CONNECT_TIMEOUT`, `REDIS_COMMAND_TIMEOUT` | Rate-limiter and readiness Redis timeouts |
| `FINWALLET_RESET_FRONTEND_ORIGIN`, `SMTP_HOST`, `SMTP_PORT`, `SMTP_USERNAME`, `SMTP_PASSWORD`, `SMTP_AUTH`, `SMTP_STARTTLS_ENABLED`, `SMTP_STARTTLS_REQUIRED` | Optional password recovery and SMTP settings |

Compose supplies service-name connection URLs, runtime usernames and TLS settings. The host Maven and optional standalone Redis and Mailpit workflows can continue to use the direct-connection variables in `.env.example`. For mail from Compose, point `SMTP_HOST` at a host or service reachable from the backend container. The default host address `host.docker.internal` is available on Docker Desktop. Linux installations may require a reachable SMTP hostname or an explicit host-gateway mapping.

```sh
docker compose build
docker compose up -d --wait --wait-timeout 180
docker compose ps -a
python3 scripts/compose-smoke.py
```

The smoke test checks runtime database login and privileges, Redis, both HTTPS readiness endpoints, and a synthetic 1,000 sen deposit followed by a 250 sen refund. It leaves a uniquely named test wallet with 750 sen in the Compose database.

Use the generated certificate to call the host API.

```sh
mkdir -p target
docker compose cp backend:/trust/backend.pem ./target/compose-backend.pem
curl --cacert ./target/compose-backend.pem https://127.0.0.1:8443/health/ready
```

Substitute your configured host port. Keep certificate verification enabled for client calls. For the native TanStack Start frontend, follow the [frontend HTTPS setup](../../finwallet-frontend/README.md#2-connect-to-the-docker-compose-backend).

## Startup and isolation

1. PostgreSQL initializes each new named volume with a migration owner and a separate restricted runtime login. Docker runs initialization only for an empty data directory.
2. After PostgreSQL accepts TCP connections, each one-shot migration job runs Flyway as its database owner and installs the scoped runtime grants. The jobs must exit successfully before their application starts.
3. A network-disabled one-shot job creates separate private keystores and a public trust bundle. The applications use HTTPS with hostname validation over the `payments` network. The backend contacts `https://gateway:8090`, and the gateway posts signed webhooks to `https://backend:8080`.
4. The gateway readiness check uses its restricted database login. The backend starts after gateway and Redis are healthy, and its readiness check verifies its own runtime database login and Redis.

Only the backend publishes a host port, bound to `127.0.0.1`. Separate internal networks carry database traffic. Redis is unauthenticated within the backend's private data network and its counters are ephemeral. The gateway and backend containers run as UID 10001 and use only their respective runtime credentials. The guarded direct-development funding route stays disabled in Compose.

The gateway's refund limit check takes a transaction-scoped PostgreSQL advisory lock keyed by the original payment reference. This serializes concurrent refunds while keeping accepted payment rows immutable to the runtime login. Gateway runtime updates are limited to outbox delivery fields.

## Stop, rebuild and troubleshoot

```sh
docker compose stop
docker compose up -d --build --wait --wait-timeout 180
docker compose logs backend-migrate gateway-migrate tls backend gateway
docker compose down
```

`stop` and `down` preserve named volumes. After an app or migration change, rebuild and bring the stack up together so Flyway runs first. If a migration job fails, inspect the logs and resolve the migration or credential issue before retrying. Avoid switching an existing named volume to a different bootstrap password by editing `.env`; rotate roles explicitly or start a fresh project with `docker compose -p <new-project> ...`. Wait for a prior app instance to stop before applying incompatible schema changes.

Certificates last one year. If verification fails after expiration or a TLS password change, stop the stack and remove only the project's `backend-key`, `gateway-key`, and `local-trust` volumes before restarting. Check exact volume names and refresh any cached copies of the certificates. Keep this local trust material out of production. The JVM trust bundle in Compose contains only the two simulator certificates, so a custom authenticated TLS SMTP service may also require its CA in the trust bundle.

**Destructive reset for disposable Compose data only**

```sh
docker compose down --volumes
```

That command deletes both databases and TLS material for the selected Compose project, including payment and refund records. Verify the project name before running it. The stack uses its own named volumes and never mounts an existing host PostgreSQL data directory.

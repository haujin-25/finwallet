# External HTTP payment gateway simulator

FinWallet and the simulator are two HTTP processes. The simulator has its own PostgreSQL database, Flyway history, payment instructions, and delivery outbox. It performs no wallet or ledger writes. FinWallet's existing verified settlement transaction handles journal posting, reservations, and event deduplication.

## Local startup

1. Create a separate database and login in local PostgreSQL. Set the login password interactively and pass it as `GATEWAY_DB_PASSWORD`.

   ```sql
   CREATE ROLE finwallet_gateway LOGIN;
   \password finwallet_gateway
   CREATE DATABASE finwallet_gateway OWNER finwallet_gateway;
   ```

2. Configure the normal FinWallet datasource, JWT secret, and Redis as usual. Copy the gateway settings from [the environment template](../.env.example) into your local environment. Generate separate `GATEWAY_API_SECRET` and `GATEWAY_WEBHOOK_SECRET` values with `openssl rand -hex 32`. Both processes need both values and the same merchant. Keep the gateway database credentials on the simulator process.

3. From `finwallet-api`, start the gateway in its own terminal. It binds only to loopback and migrates its own database.

   ```sh
   ./mvnw spring-boot:run -Dfinwallet.main-class=finwallet_gateway.GatewayApplication
   ```

4. In another terminal start FinWallet with `FINWALLET_DEPLOYMENT_MODE=local` and `FINWALLET_GATEWAY_ENABLED=true`. Apply backend V18 and reapply the [runtime grants](database-runtime-roles.md) if using a restricted database role. Start FinWallet with the usual `./mvnw spring-boot:run` command. Keep both listeners local. The original guarded development simulator remains available for its own instructions when its existing configuration is enabled. With HTTP gateway mode enabled, new funding requests use the HTTP simulator.

## Configuration

| Variable | Purpose |
| --- | --- |
| `FINWALLET_GATEWAY_ENABLED` | Opt in to the HTTP adapter and dispatcher in explicit local mode. Default false. |
| `FINWALLET_GATEWAY_BASE_URL` | Gateway HTTP origin. Default `http://127.0.0.1:8090`. |
| `FINWALLET_GATEWAY_DISPATCH_DELAY` | Time between backend dispatch batches. Default `PT1S`. |
| `GATEWAY_API_SECRET` | Bearer credential for initiation and evidence retrieval. |
| `GATEWAY_WEBHOOK_SECRET` | Independent HMAC key for webhook bodies and reconciliation responses. |
| `GATEWAY_MERCHANT` | Shared merchant identifier, persisted on new instructions. Default `FINWALLET_DEMO`. |
| `GATEWAY_DB_URL`, `GATEWAY_DB_USER`, `GATEWAY_DB_PASSWORD` | Standalone gateway database connection. |
| `GATEWAY_PORT`, `GATEWAY_WEBHOOK_URL` | Gateway port and fixed FinWallet callback URL. Default port 8090. Set the URL explicitly. |
| `GATEWAY_SCENARIO` | SUCCESS, FAILURE, DELAYED, TIMEOUT, DUPLICATE, OUT_OF_ORDER, or CONFLICT. Restart the simulator to change behavior for new instructions. |
| `GATEWAY_DELAY`, `GATEWAY_RETRY_BASE`, `GATEWAY_MAX_ATTEMPTS` | Delay for delayed confirmation, initial retry backoff, maximum outbox delivery attempts. Defaults PT5S, PT1S, and 8. |

## Payment flow and recovery

Submit a deposit or an already-funded withdrawal using the normal customer JWT, JSON body, and idempotency key.

```sh
curl -sS "$API/deposits" -H "Authorization: Bearer $JWT" \
  -H 'Content-Type: application/json' --data '{"amount":500,"idempotencyKey":"http-demo-1"}'
curl -sS "$API/funding/$REFERENCE" -H "Authorization: Bearer $JWT"
```

FinWallet persists the original instruction first. For withdrawals it commits the dispatch claim before making an HTTP call. It sends the stored merchant, payment reference, original instruction reference, amount, currency and direction. The original instruction reference is its stable gateway idempotency key. The gateway inserts the payment and outbox jobs in one transaction before returning 202. Repeating the same instruction returns its acknowledgment. A reused key or reference with different details returns 409.

A lost acknowledgment can trigger another initiation with the same identity. FinWallet records up to six attempts with backoff and stops dispatch retries once a withdrawal enters review. An unresolved timeout or absent gateway record keeps the reservation. For missed callbacks, an administrator can fetch the gateway's signed canonical outcome and apply it through the usual verifier.

```sh
curl -sS -X POST "$API/admin/funding/$REFERENCE/gateway-reconcile" \
  -H "Authorization: Bearer $ADMIN_JWT"
```

Reconciliation returns 200 with verified funding state, or 202 when canonical evidence is unavailable. The gateway's TIMEOUT scenario creates a payment with no terminal evidence. DELAYED becomes available at its scheduled time. DUPLICATE repeats the event ID. OUT_OF_ORDER delivers an older nonfinal event after terminal success. CONFLICT sends a contradictory terminal event that FinWallet records without changing the first outcome.

## Delivery and security

The outbox persists exact JSON bytes and signs each delivery using HMAC-SHA256 over `<Unix seconds>.<raw body>`. FinWallet rejects malformed or oversized bodies, missing or duplicate signature headers, bad signatures, and delivery timestamps outside five minutes. Retries sign the unchanged event using a fresh delivery timestamp. The occurrence timestamp stays stable for settlement validation. Synchronize clocks on both hosts.

Delivery retries transport failures, 408, 429 and 5xx with exponential backoff capped at 60 seconds. Exhausted or permanently rejected deliveries remain in the outbox with a dead timestamp. A committed delivery claim expires after 30 seconds if the gateway stops before recording its result. The canonical event remains retrievable after dead-lettering. The customer cannot choose a scenario or supply a callback URL.

The simulator uses fixed, authenticated endpoints and loopback HTTP or HTTPS. Keep both credentials secret and exclude request bodies and authentication headers from diagnostic logs. The database records are simulator evidence. Real payment processing would require a provider integration and an external statement reconciliation process.

Operational limits include a fixed merchant, bounded batches and retries, and no automated retention or redrive of dead jobs. An accepted deposit can remain pending if no terminal evidence ever arrives. Unknown withdrawals still require review. The HTTP simulator is deliberately disabled in production mode.

[Refund request, settlement, and reconciliation](refunds.md)

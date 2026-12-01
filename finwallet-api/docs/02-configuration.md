# Configuration

Spring Boot reads environment variables from the process that starts it. The backend does not automatically load `.env`. The funding script reads its own environment as well. Use [.env.example](../.env.example) as a shell-compatible template and keep real values in the ignored `.env`.

| Variable | Required and purpose | Example | Reader and when to reload |
| --- | --- | --- | --- |
| `JWT_SECRET` | Required for normal backend startup. HMAC signing key. The source defines no production fallback. | Generate with `openssl rand -hex 64`. | Spring. Restart. A change invalidates prior tokens. |
| `JWT_EXPIRATION_SECONDS` | Optional. Access JWT lifetime in seconds, 1–900. Default 900. | `900` | Spring. Restart. Existing tokens keep their signed expiry. |
| `FINWALLET_REFRESH_LIFETIME_SECONDS` | Optional. Absolute lifetime for new refresh sessions in seconds, 1–604800. Default seven days. | `604800` | Spring. Restart. Existing sessions keep their stored expiry. |
| `FINWALLET_ALLOW_INSECURE_LOCALHOST_COOKIE` | Optional. Permit a non-Secure refresh cookie on direct loopback HTTP. Default false. | `false` | Spring. Restart. Keep false on deployed servers. |
| `SPRING_DATASOURCE_URL` | Set for a different database. Default targets local `finwallet` on 5432. | `jdbc:postgresql://127.0.0.1:5432/finwallet_test` | Spring and Spring integration tests. Restart or rerun tests. |
| `SPRING_DATASOURCE_USERNAME` | Override the configured local role as needed. | `finwallet_user` | Spring and integration tests. Restart or rerun. |
| `SPRING_DATASOURCE_PASSWORD` | Set to the actual password for your local database role. | `REPLACE_WITH_LOCAL_DATABASE_PASSWORD` | Spring and integration tests. Restart or rerun. |
| `SPRING_PROFILES_ACTIVE` | Optional for normal API. Explicit `local` or `test` is required for dev settlement. | `local` | Spring. Restart. |
| `FINWALLET_DEPLOYMENT_MODE` | Defaults to `production`. Local settlement also requires explicit `local` mode and a loopback listener. | `local` | Spring. Restart. |
| `FINWALLET_DEV_FUNDING_ENABLED` | Optional. Explicit `true` enables the dev route subject to the profile gate. Default is off. | `false` | Spring. Restart. |
| `FINWALLET_DEV_FUNDING_TOKEN` | Required to use the dev endpoint and script. Independent token of at least 32 characters. The script expects printable, non-space ASCII. | Generate with `openssl rand -hex 32`. | Spring and script. Restart Spring and update the script shell. |
| `FINWALLET_DEV_API_URL` | Required by the script. Explicit literal IPv4 loopback URL and port, without `/api` or a trailing slash. | `http://127.0.0.1:8080` | Script. Set before the next run. |
| `SERVER_ADDRESS` | Optional Spring Boot listener bind address. Use loopback for local funding. | `127.0.0.1` | Spring. Restart. |
| `SERVER_PORT` | Optional HTTP port override. | `8080` | Spring. Restart. Match the script URL. |
| `SERVER_FORWARD_HEADERS_STRATEGY` | Keep `none` so the limiter can validate the actual proxy peer. | `none` | Spring. Restart. |
| `JAVA_HOME` | Set when the shell selects the wrong JDK. | `/path/to/jdk-21/Contents/Home` | Maven Wrapper/JVM launch. Restart or rerun. |

Datasource, server, and profile settings use Spring property binding. The script reads only `FINWALLET_DEV_API_URL` and `FINWALLET_DEV_FUNDING_TOKEN`. The tests load a separate test JWT signing property. `spring.jpa.hibernate.ddl-auto=validate`, SQL logging, and `spring.jpa.open-in-view=false` are in [application.properties](../src/main/resources/application.properties). Flyway owns schema changes.

## Export settings to child processes

```sh
set -a
source ./.env
set +a
```

`source` evaluates trusted shell assignments. `set -a` exports subsequent assignments to child processes, and `set +a` stops automatic exports. Use `NAME='value'` without spaces around `=`. Quote whitespace and shell metacharacters. Start Spring from the same configured shell. A running JVM retains its startup environment. Re-sourcing a file in another terminal affects only future processes in that terminal.

Generate signing and development tokens separately. Keep them away from source control, logs, shell traces, and browser settings. A placeholder is not a configured key. Avoid printing the active environment to debug credentials.

## Transfer policy

Optional limits and risk thresholds are configured under `finwallet.transfer`. See [Transfer limits and risk controls](transfer-limits-and-risk.md) for every property, a `SPRING_APPLICATION_JSON` example, and restart guidance.

## Profiles and settlement

The dev controller and its security chain require the flag and a nonempty active-profile set containing only `local` and/or `test`. An unset active profile, a default-only local profile, or a mixed set such as `local,production` disables the controller. The `test` profile alone does not enable it. The route also requires loopback and the separate token.

The token can settle any known funding reference in the connected database. Use an isolated test database and direct loopback access. Keep the flag disabled on shared or production deployments. See [the local funding guide](wallet-funding.md) for the setup and [security](07-security.md) for boundaries.

## Redis and authentication limits

| Environment variable | Default | Purpose |
| --- | --- | --- |
| `REDIS_HOST`, `REDIS_PORT` | `127.0.0.1`, `6379` | Standalone Redis host and port |
| `REDIS_USERNAME`, `REDIS_PASSWORD` | Unset | Optional Redis ACL username and password |
| `REDIS_SSL` | `false` | Enable TLS for the Redis connection |
| `REDIS_CONNECT_TIMEOUT`, `REDIS_COMMAND_TIMEOUT` | `250ms` each | Keep authentication delays short during outages |
| `FINWALLET_RATE_NAMESPACE` | `default` | Share within one deployment and isolate keys between environments |
| `FINWALLET_RATE_KEY_SECRET` | Falls back to mandatory `JWT_SECRET` | HMAC key for account and IP identifiers. Use a dedicated stable secret of at least 32 characters in deployment |
| `FINWALLET_TRUSTED_PROXIES` | Empty | Comma-separated literal IP addresses of trusted proxy peers |
| `FINWALLET_LOGIN_IP_LIMIT`, `FINWALLET_LOGIN_IP_WINDOW` | `20`, `60` | Login requests by IP, with window in seconds |
| `FINWALLET_LOGIN_PAIR_LIMIT`, `FINWALLET_LOGIN_PAIR_WINDOW` | `10`, `900` | Login attempts by IP and normalized account identifier |
| `FINWALLET_LOGIN_FAILURE_LIMIT`, `FINWALLET_LOGIN_FAILURE_WINDOW` | `5`, `900` | Credential failures by normalized account identifier |
| `FINWALLET_ACCOUNT_THROTTLE` | `900` | Throttle in seconds after reaching the failure threshold, capped at 900 |
| `FINWALLET_REGISTRATION_IP_LIMIT`, `FINWALLET_REGISTRATION_IP_WINDOW` | `10`, `60` | Shared per-IP budget for both registration URLs |
| `FINWALLET_REFRESH_IP_LIMIT`, `FINWALLET_REFRESH_IP_WINDOW` | `30`, `60` | Refresh requests by IP |

Use the same Redis, namespace, HMAC key, thresholds, and windows on every replica. Changing the namespace or HMAC key starts fresh limits for affected identities. Keep Redis private and enable authentication and TLS where the network boundary requires them.

## Password recovery and SMTP

| Environment variable | Default | Purpose |
| --- | --- | --- |
| `FINWALLET_RESET_FRONTEND_ORIGIN` | `http://localhost:3000` | Single trusted origin for links. Must be HTTPS or loopback HTTP. Use an origin without a path, query, fragment, or credentials |
| `FINWALLET_RESET_MAIL_FROM` | `no-reply@finwallet.test` | Sender address. Configure a verified sender in deployment |
| `SMTP_HOST`, `SMTP_PORT` | `127.0.0.1`, `1025` | SMTP server and port |
| `SMTP_USERNAME`, `SMTP_PASSWORD` | Unset | Provider credentials supplied through the environment or a secret manager |
| `SMTP_AUTH` | `false` | Require SMTP authentication when enabled |
| `SMTP_STARTTLS_ENABLED`, `SMTP_STARTTLS_REQUIRED` | `false` | Enable and require STARTTLS. Set both to true for a deployment using authenticated submission over STARTTLS |
| `FINWALLET_FORGOT_IP_LIMIT`, `FINWALLET_FORGOT_IP_WINDOW` | `10`, `60` | Forgot-password requests per IP, window in seconds |
| `FINWALLET_FORGOT_ACCOUNT_LIMIT`, `FINWALLET_FORGOT_ACCOUNT_WINDOW` | `3`, `900` | Forgot-password requests per HMAC account identifier |
| `FINWALLET_RESET_IP_LIMIT`, `FINWALLET_RESET_IP_WINDOW` | `15`, `60` | Reset submissions per IP |

The loopback defaults work with Mailpit. Deployments should configure provider authentication, transport encryption, and a trusted frontend origin explicitly.

## Withdrawal lifecycle

| Environment variable | Default | Purpose |
| --- | --- | --- |
| `FINWALLET_WITHDRAWAL_RESERVATION_TIMEOUT` | `PT15M` | Deadline for a reserved withdrawal to be claimed |
| `FINWALLET_WITHDRAWAL_PROCESSING_TIMEOUT` | `PT30M` | Review deadline recorded at the dispatch claim |
| `FINWALLET_WITHDRAWAL_SWEEP_DELAY` | `PT30S` | Fixed delay between sweeps |
| `FINWALLET_WITHDRAWAL_BATCH_SIZE` | `100` | Due operations per sweep, 1–1000 |

[Withdrawal lifecycle](withdrawal-lifecycle.md) · [External gateway environment variables](external-gateway-simulator.md#configuration)

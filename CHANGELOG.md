# Changelog

## [Unreleased]

### Added

- Add OpenTelemetry tracing for Spring MVC, authenticated simulator lookups and dispatch, independent signed callbacks, and the Node BFF. Apply private, bounded deployment trace evidence checks while retaining the existing financial and metrics gates.
- Added allowlisted operational JSON events, per-hop request correlation and transaction-aware financial outcome diagnostics.
- Added bounded sanitized Docker build-failure evidence and mandatory correlation checks for deployment smoke.

### Fixed

- Clear the reported frontend dependency advisories with targeted Vite, Vitest and transitive updates. Record the remaining PostgreSQL and Redis image release blockers.

- Preserve exact monetary values through the public API with safe JSON numbers and decimal strings for larger signed-BIGINT amounts.

- Coordinate live wallet and activity reads with session-scoped queries, visibility-aware polling, and cancellation of obsolete snapshots.

- Integrate Spring credential rotation and revocation in the BFF with server-side sessions, single-flight refresh, and session-scoped caches.

- Isolate frontend request diagnostics and prevent raw server errors or browser preview telemetry from exposing sensitive values.

- Default frontend builds to live API mode and require an explicit HTTPS Spring upstream at release runtime.

- Clean up frontend formatting and Fast Refresh exports, remove both carousel listeners on unmount, and cover wallet activity directions and final-page controls.

- Show live wallet activity on the Transactions page, including settled deposits and refunds, with server-side type filtering.

- Configure native frontend development against the Compose HTTPS backend using the exported backend certificate for Node trust and live API mode.

### Added

- Document the completed Feature 18 CI handover and native hosted failure drill. Release remains blocked by the infrastructure image security gate.

- Document PostgreSQL and Redis vulnerability applicability by exact image and retain the unresolved release blockers.

- Require fresh dependency, container and secret scan evidence in Feature 18.7. Pin the patched Node CI runtime and retain sanitized deployment timing.

- Add Feature 18.6 isolated deployment verification with Compose, restricted-role financial smoke tests, a compiled HTTPS BFF and Playwright Firefox.

- Require Docker builds and offline inspection of the backend, gateway and migrator targets in Feature 18.5. Pin Temurin base indexes and keep the Maven Wrapper ZIP checksum active in clean builds.

- Add a disposable backend CI launcher, PostgreSQL bootstrap isolation and mandatory backend and gateway migration-upgrade checks for Feature 18.4.

- Add the Feature 18.3 frontend CI job with a frozen Bun install, mandatory Vitest evidence, compiled Node release-policy checks and a shared backend/frontend quality gate.

- Add the Feature 18.2 backend CI workflow with disposable PostgreSQL and Redis, restricted-role verification and mandatory Surefire test evidence.

- Document the Feature 17E release verification baseline, minimum Node runtime, and recommended CI gates.

- Add `bun run dev:local` to start the frontend with the Compose backend public certificate and recovery instructions if it is missing.

- Optional outgoing transfer amount and count limits with a configurable daily timezone.
- Informational transfer risk alerts for large transfers, rapid transfers, and multiple recipients. Alerts commit with the transfer and are available through an admin-only report.

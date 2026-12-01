# Changelog

## [Unreleased]

### Fixed

- Preserve exact monetary values through the public API with safe JSON numbers and decimal strings for larger signed-BIGINT amounts.

- Coordinate live wallet and activity reads with session-scoped queries, visibility-aware polling, and cancellation of obsolete snapshots.

- Integrate Spring credential rotation and revocation in the BFF with server-side sessions, single-flight refresh, and session-scoped caches.

- Isolate frontend request diagnostics and prevent raw server errors or browser preview telemetry from exposing sensitive values.

- Default frontend builds to live API mode and require an explicit HTTPS Spring upstream at release runtime.

- Clean up frontend formatting and Fast Refresh exports, remove both carousel listeners on unmount, and cover wallet activity directions and final-page controls.

- Show live wallet activity on the Transactions page, including settled deposits and refunds, with server-side type filtering.

- Configure native frontend development against the Compose HTTPS backend using the exported backend certificate for Node trust and live API mode.

### Added

- Document the Feature 17E release verification baseline, minimum Node runtime, and recommended CI gates.

- Add `bun run dev:local` to start the frontend with the Compose backend public certificate and recovery instructions if it is missing.

- Optional outgoing transfer amount and count limits with a configurable daily timezone.
- Informational transfer risk alerts for large transfers, rapid transfers, and multiple recipients. Alerts commit with the transfer and are available through an admin-only report.

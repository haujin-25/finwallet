type ServerCode =
  | "INVALID_RELEASE_CONFIGURATION"
  | "REQUEST_HANDLER_FAILED"
  | "FRAMEWORK_ERROR"
  | "SERVER_RESPONSE_FAILED"
  | "AUTH_REFRESH_UNCONFIRMED"
  | "AUTH_LOGOUT_UNCONFIRMED"
  | "UPSTREAM_UNREACHABLE"
  | "UPSTREAM_SERVER_ERROR"
  | "UPSTREAM_INVALID_RESPONSE";

export type Diagnostic =
  | { event: "browser_error"; operation: "route_boundary"; code: "RENDER_FAILED" }
  | {
      event: "request_error";
      operation: "frontend_request" | "spring_api";
      code: ServerCode;
      requestId: string;
      durationMs: number;
      status?: number;
    };

// Callers supply diagnostic facts only. Error objects and request data are outside this interface.
export function writeDiagnostic(
  diagnostic: Diagnostic,
  sink: (line: string) => void = (line) => console.error(line),
): void {
  try {
    const { event, operation, code } = diagnostic;
    const fields =
      event === "request_error"
        ? {
            requestId: diagnostic.requestId,
            durationMs: diagnostic.durationMs,
            status: diagnostic.status,
          }
        : {};
    sink(
      JSON.stringify({ event, operation, code, timestamp: new Date().toISOString(), ...fields }),
    );
  } catch {
    // A broken log sink must not interfere with a response or a React error boundary.
  }
}

export function reportBrowserFailure(): void {
  if (import.meta.env.DEV && typeof window !== "undefined") {
    writeDiagnostic({ event: "browser_error", operation: "route_boundary", code: "RENDER_FAILED" });
  }
}

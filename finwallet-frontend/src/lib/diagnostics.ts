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

type RequestLink = {
  requestId: string;
  durationMs: number;
  status?: number;
};

export type Diagnostic =
  | (RequestLink & {
      event: "upstream_completed";
      operation: "spring_api";
      downstreamRequestId?: string;
    })
  | (RequestLink & { event: "request_completed"; operation: "frontend_request" })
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
    const { event, operation } = diagnostic;
    const status = "status" in diagnostic ? diagnostic.status : undefined;
    const fields = {
      timestamp: new Date().toISOString(),
      level: event.endsWith("_error") || (status ?? 0) >= 500 ? "WARN" : "INFO",
      service: event === "browser_error" ? "finwallet-browser" : "finwallet-bff",
      event,
      operation,
      outcome:
        event.endsWith("_error") || (status ?? 0) >= 500
          ? "failed"
          : (status ?? 0) >= 400
            ? "rejected"
            : "completed",
      ...("code" in diagnostic && { code: diagnostic.code, errorCategory: diagnostic.code }),
      ...("requestId" in diagnostic && {
        requestId: diagnostic.requestId,
        correlationId: diagnostic.requestId,
        durationMs: diagnostic.durationMs,
        status,
      }),
      ...(event === "upstream_completed" && {
        downstreamRequestId: diagnostic.downstreamRequestId,
      }),
    };
    sink(JSON.stringify(fields));
  } catch {
    // A broken log sink must not interfere with a response or a React error boundary.
  }
}

export function reportBrowserFailure(): void {
  if (import.meta.env.DEV && typeof window !== "undefined") {
    writeDiagnostic({ event: "browser_error", operation: "route_boundary", code: "RENDER_FAILED" });
  }
}

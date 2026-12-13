import { AsyncLocalStorage } from "node:async_hooks";
import { writeDiagnostic, type Diagnostic } from "./diagnostics";
import { renderErrorPage } from "./error-page";
import { activeTraceIds, linkTraceResponse, withTrace } from "./tracing.server";

type RequestContext = { id: string; startedAt: number; closed: boolean; frameworkError: boolean };
type RequestCode = Extract<Diagnostic, { event: "request_error" }>["code"];

const requestContext = new AsyncLocalStorage<RequestContext>();
let diagnosticSink: ((line: string) => void) | undefined;

// TanStack and React's SSR internals can log raw errors before returning a Response.
// Gate those calls by request context. Startup and unrelated host logs keep their sinks.
export function installRequestConsoleGuard(): () => void {
  if (diagnosticSink) return () => undefined;
  const { error, warn } = console;
  diagnosticSink = error.bind(console);
  const guardedError = (...args: unknown[]) => {
    const context = requestContext.getStore();
    if (!context) {
      error.apply(console, args);
    } else if (!context.closed && !context.frameworkError) {
      context.frameworkError = true;
      reportRequestFailure("frontend_request", "FRAMEWORK_ERROR");
    }
  };
  const guardedWarn = (...args: unknown[]) => {
    if (!requestContext.getStore()) warn.apply(console, args);
  };
  console.error = guardedError;
  console.warn = guardedWarn;
  return () => {
    if (console.error === guardedError) console.error = error;
    if (console.warn === guardedWarn) console.warn = warn;
    diagnosticSink = undefined;
  };
}

export function reportRequestFailure(
  operation: "frontend_request" | "spring_api",
  code: RequestCode,
  status?: number,
): void {
  const context = requestContext.getStore();
  if (!context || context.closed) return;
  writeDiagnostic(
    {
      event: "request_error",
      operation,
      code,
      requestId: context.id,
      ...activeTraceIds(),
      durationMs: Math.round(performance.now() - context.startedAt),
      ...(status !== undefined && { status }),
    },
    diagnosticSink,
  );
}

export function reportUpstreamCompletion(response: Response, started: number): void {
  const context = requestContext.getStore();
  if (!context || context.closed) return;
  const upstreamId = response.headers.get("x-request-id");
  linkTraceResponse(upstreamId);
  writeDiagnostic(
    {
      event: "upstream_completed",
      operation: "spring_api",
      requestId: context.id,
      ...activeTraceIds(),
      ...(upstreamId?.length === 36 &&
        /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/.test(upstreamId) && {
          downstreamRequestId: upstreamId,
        }),
      durationMs: Math.round(performance.now() - started),
      status: response.status,
    },
    diagnosticSink,
  );
}

export function errorResponse(status = 500, requestId?: string): Response {
  const headers = new Headers({
    "content-type": "text/html; charset=utf-8",
    "cache-control": "no-store",
  });
  if (requestId) headers.set("x-request-id", requestId);
  return new Response(renderErrorPage(), { status, headers });
}

export function handleRequest(
  handler: () => Response | Promise<Response>,
  validate: () => void,
): Promise<Response> {
  const context = {
    id: crypto.randomUUID(),
    startedAt: performance.now(),
    closed: false,
    frameworkError: false,
  };
  return withTrace("frontend_request", context.id, () =>
    requestContext.run(context, async () => {
      try {
        try {
          validate();
        } catch {
          reportRequestFailure("frontend_request", "INVALID_RELEASE_CONFIGURATION", 500);
          return errorResponse(500, context.id);
        }

        const response = await handler();
        if (response.status < 500) {
          writeDiagnostic(
            {
              event: "request_completed",
              operation: "frontend_request",
              requestId: context.id,
              ...activeTraceIds(),
              durationMs: Math.round(performance.now() - context.startedAt),
              status: response.status,
            },
            diagnosticSink,
          );
          try {
            response.headers.set("x-request-id", context.id);
            return response;
          } catch {
            // Fetch and redirect responses can carry immutable headers.
            const headers = new Headers(response.headers);
            headers.set("x-request-id", context.id);
            return new Response(response.body, {
              status: response.status,
              statusText: response.statusText,
              headers,
            });
          }
        }

        reportRequestFailure("frontend_request", "SERVER_RESPONSE_FAILED", response.status);
        void response.body?.cancel().catch(() => undefined);
        return errorResponse(response.status, context.id);
      } catch {
        reportRequestFailure("frontend_request", "REQUEST_HANDLER_FAILED", 500);
        return errorResponse(500, context.id);
      } finally {
        context.closed = true;
      }
    }),
  );
}

import { AsyncLocalStorage } from "node:async_hooks";
import { ROOT_CONTEXT, SpanKind, SpanStatusCode, trace, type Span } from "@opentelemetry/api";
import {
  TraceIdRatioBasedSampler,
  TracerProvider,
  type ReadableSpan,
} from "@opentelemetry/sdk-trace";

type Operation = "frontend_request" | "spring_api";
type Scope = { span: Span; requestId: string; downstreamRequestId?: string; closed: boolean };
const active = new AsyncLocalStorage<Scope>();
const requestIdPattern = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;

const rawRate = process.env["FINWALLET_TRACE_SAMPLE_RATE"];
const rate = rawRate?.trim() ? Number(rawRate) : 0.1;
let remaining = 512;
const provider = new TracerProvider({
  sampler: new TraceIdRatioBasedSampler(rate >= 0 && rate <= 1 ? rate : 0.1),
  spanLimits: { attributeCountLimit: 1, attributeValueLengthLimit: 128, eventCountLimit: 0 },
  spanProcessors:
    process.env["FINWALLET_TRACE_EVIDENCE"] === "true"
      ? [
          {
            onStart() {},
            onEnd: writeCompleted,
            forceFlush: async () => {},
            shutdown: async () => {},
          },
        ]
      : [],
});
const tracer = provider.getTracer("finwallet-bff");

function writeCompleted(span: ReadableSpan) {
  const scope = active.getStore();
  if (!scope || remaining <= 0) return;
  remaining--;
  try {
    const { traceId, spanId } = span.spanContext();
    process.stdout.write(
      JSON.stringify({
        service: "finwallet-bff",
        event: "trace_completed",
        operation: span.name,
        kind: span.kind === SpanKind.SERVER ? "SERVER" : "CLIENT",
        traceId,
        spanId,
        parentSpanId: span.parentSpanContext?.spanId,
        requestId: scope.requestId,
        downstreamRequestId: scope.downstreamRequestId,
        durationMs: Math.floor(span.duration[0] * 1000 + span.duration[1] / 1_000_000),
        outcome: span.status.code === SpanStatusCode.ERROR ? "ERROR" : "UNSET",
      }) + "\n",
    );
  } catch {
    // Evidence is best effort and contains only fixed fields.
  }
}

export function activeTraceIds() {
  const scope = active.getStore();
  if (!scope || scope.closed) return {};
  const context = scope.span.spanContext();
  return { traceId: context.traceId, spanId: context.spanId };
}

export function linkTraceResponse(requestId: string | null) {
  const scope = active.getStore();
  if (scope && !scope.closed && requestId && requestIdPattern.test(requestId)) {
    scope.downstreamRequestId = requestId;
  }
}

export async function withTrace<T>(
  operation: Operation,
  requestId: string | undefined,
  run: () => Promise<T>,
): Promise<T> {
  const parent = active.getStore();
  const id = requestId ?? parent?.requestId;
  if (!id || (operation === "spring_api" && (!parent || parent.closed))) return run();
  const context =
    operation === "spring_api" && parent ? trace.setSpan(ROOT_CONTEXT, parent.span) : ROOT_CONTEXT;
  const span = tracer.startSpan(
    operation,
    {
      kind: operation === "frontend_request" ? SpanKind.SERVER : SpanKind.CLIENT,
    },
    context,
  );
  const scope = { span, requestId: id, closed: false };
  return active.run(scope, async () => {
    try {
      const result = await run();
      if (result === null || (result instanceof Response && result.status >= 500)) {
        span.setStatus({ code: SpanStatusCode.ERROR });
      }
      return result;
    } catch (failure) {
      span.setStatus({ code: SpanStatusCode.ERROR });
      throw failure;
    } finally {
      scope.closed = true;
      span.end();
    }
  });
}

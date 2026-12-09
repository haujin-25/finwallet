import { afterEach, expect, it, vi } from "vitest";

afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllEnvs();
  vi.unstubAllGlobals();
});

it("captures completed BFF spans and isolates concurrent request roots", async () => {
  vi.resetModules();
  vi.stubEnv("FINWALLET_TRACE_SAMPLE_RATE", "1");
  vi.stubEnv("FINWALLET_TRACE_EVIDENCE", "true");
  const output = vi.spyOn(process.stdout, "write").mockImplementation(() => true);
  const { activeTraceIds, linkTraceResponse, withTrace } = await import("./tracing.server");
  const first = crypto.randomUUID();
  const second = crypto.randomUUID();
  const downstream = crypto.randomUUID();
  const request = (id: string) =>
    withTrace("frontend_request", id, async () => {
      const root = activeTraceIds();
      await withTrace("spring_api", undefined, async () => {
        await Promise.resolve();
        linkTraceResponse(downstream);
        expect(activeTraceIds().traceId).toBe(root.traceId);
        expect(activeTraceIds().spanId).not.toBe(root.spanId);
        return new Response(null, { status: id === first ? 503 : 403 });
      });
      expect(activeTraceIds()).toEqual(root);
      return root;
    });
  const [one, two] = await Promise.all([request(first), request(second)]);
  expect(one.traceId).not.toBe(two.traceId);
  expect(activeTraceIds()).toEqual({});
  const records = output.mock.calls.map(([line]) => JSON.parse(String(line)));
  output.mockRestore();
  expect(records).toHaveLength(4);
  for (const [id, root, outcome] of [
    [first, one, "ERROR"],
    [second, two, "UNSET"],
  ] as const) {
    expect(records).toContainEqual(
      expect.objectContaining({
        event: "trace_completed",
        kind: "SERVER",
        requestId: id,
        ...root,
      }),
    );
    expect(records).toContainEqual(
      expect.objectContaining({
        event: "trace_completed",
        kind: "CLIENT",
        requestId: id,
        traceId: root.traceId,
        parentSpanId: root.spanId,
        downstreamRequestId: downstream,
        outcome,
      }),
    );
  }
});

it("keeps the Spring trace boundary while preserving response-ID linkage", async () => {
  vi.resetModules();
  vi.stubEnv("FINWALLET_API_BASE_URL", "https://example.test/api");
  vi.stubEnv("FINWALLET_TRACE_SAMPLE_RATE", "1");
  vi.stubEnv("FINWALLET_TRACE_EVIDENCE", "true");
  const fakeTrace = "00-" + "f".repeat(32) + "-" + "e".repeat(16) + "-01";
  const downstream = crypto.randomUUID();
  const output = vi.spyOn(process.stdout, "write").mockImplementation(() => true);
  const fetcher = vi.fn(async (_: string, options: RequestInit) => {
    const headers = new Headers(options.headers);
    expect(headers.has("traceparent")).toBe(false);
    expect(headers.has("tracestate")).toBe(false);
    expect(headers.has("baggage")).toBe(false);
    return new Response(null, { headers: { "x-request-id": downstream } });
  });
  vi.stubGlobal("fetch", fetcher);
  const { handleRequest } = await import("./request-diagnostics.server");
  const { springRequest } = await import("../services/api/spring-client.server");
  const response = await handleRequest(
    async () => {
      const upstream = await springRequest("/wallets/me", {
        headers: { traceparent: fakeTrace, tracestate: "x=synthetic", baggage: "canary=synthetic" },
      });
      expect(upstream?.status).toBe(200);
      return new Response(null);
    },
    () => {},
  );
  const emitted = output.mock.calls.map(([line]) => String(line));
  output.mockRestore();
  expect(fetcher).toHaveBeenCalledOnce();
  expect(emitted.join("")).not.toMatch(/synthetic|ffffffffffffffff/);
  expect(emitted.map((line) => JSON.parse(line))).toContainEqual(
    expect.objectContaining({
      kind: "CLIENT",
      requestId: response.headers.get("x-request-id"),
      downstreamRequestId: downstream,
    }),
  );
});

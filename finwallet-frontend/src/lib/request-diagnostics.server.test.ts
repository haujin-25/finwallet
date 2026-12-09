import { afterEach, describe, expect, it, vi } from "vitest";
import {
  handleRequest,
  installRequestConsoleGuard,
  reportRequestFailure,
  reportUpstreamCompletion,
} from "./request-diagnostics.server";
import { writeDiagnostic, type Diagnostic } from "./diagnostics";

const secrets = [
  "Bearer synthetic-access-jwt",
  "synthetic-refresh-token",
  "synthetic-password",
  "finwallet_session=synthetic-session-cookie",
  "Set-Cookie: synthetic-session-value",
  "synthetic-reset-token",
  "synthetic-api-key",
  "synthetic-webhook-secret",
  "synthetic-database-credential",
  "customer@example.test",
  '{"balance":212345,"recipient":"synthetic-recipient"}',
  "https://example.test/funding?token=synthetic-query",
  "synthetic-untrusted-request-id",
];

const validate = () => undefined;

function deferred() {
  let resolve!: () => void;
  const promise = new Promise<void>((done) => {
    resolve = done;
  });
  return { promise, resolve };
}

afterEach(() => vi.restoreAllMocks());

describe("request diagnostics", () => {
  it("keeps interleaved failures, response IDs and diagnostics isolated", async () => {
    const sink = vi.spyOn(console, "error").mockImplementation(() => undefined);
    const firstEntered = deferred();
    const releaseFirst = deferred();
    const first = handleRequest(async () => {
      firstEntered.resolve();
      await releaseFirst.promise;
      reportRequestFailure("spring_api", "UPSTREAM_UNREACHABLE");
      throw new Error(secrets[0], { cause: new Error(secrets[1]) });
    }, validate);

    await firstEntered.promise;
    const second = await handleRequest(async () => {
      await Promise.resolve();
      return new Response(secrets.join("\n"), {
        status: 503,
        headers: { "x-request-id": secrets[12] ?? "" },
      });
    }, validate);
    releaseFirst.resolve();
    const failed = await first;
    const firstId = failed.headers.get("x-request-id");
    const secondId = second.headers.get("x-request-id");
    expect(firstId).toMatch(/^[\da-f-]{36}$/);
    expect(secondId).toMatch(/^[\da-f-]{36}$/);
    expect(firstId).not.toBe(secondId);
    expect(second.headers.get("cache-control")).toBe("no-store");

    const records = sink.mock.calls.map(([line]) => JSON.parse(String(line)));
    expect(records).toMatchObject([
      { requestId: secondId, code: "SERVER_RESPONSE_FAILED", status: 503 },
      { requestId: firstId, code: "UPSTREAM_UNREACHABLE", operation: "spring_api" },
      { requestId: firstId, code: "REQUEST_HANDLER_FAILED", status: 500 },
    ]);
    expect(records[0]).toEqual({
      event: "request_error",
      operation: "frontend_request",
      code: "SERVER_RESPONSE_FAILED",
      errorCategory: "SERVER_RESPONSE_FAILED",
      requestId: secondId,
      correlationId: secondId,
      traceId: expect.stringMatching(/^[0-9a-f]{32}$/),
      spanId: expect.stringMatching(/^[0-9a-f]{16}$/),
      level: "WARN",
      outcome: "failed",
      service: "finwallet-bff",
      status: 503,
      durationMs: expect.any(Number),
      timestamp: expect.any(String),
    });
    const diagnosticAndResponses =
      JSON.stringify(records) + (await failed.text()) + (await second.text());
    for (const secret of secrets) expect(diagnosticAndResponses).not.toContain(secret);
  });

  it("links only a validated backend request ID on the configured response", async () => {
    const sink = vi.spyOn(console, "error").mockImplementation(() => undefined);
    const upstream = crypto.randomUUID();
    const response = await handleRequest(() => {
      reportUpstreamCompletion(
        new Response(null, { status: 403, headers: { "x-request-id": upstream } }),
        performance.now(),
      );
      reportUpstreamCompletion(
        new Response(null, { headers: { "x-request-id": secrets[12] ?? "" } }),
        performance.now(),
      );
      return new Response(null, { status: 200 });
    }, validate);
    const id = response.headers.get("x-request-id");
    expect(id).not.toBe(upstream);
    const records = sink.mock.calls.map(([line]) => JSON.parse(String(line)));
    expect(records).toMatchObject([
      {
        event: "upstream_completed",
        requestId: id,
        downstreamRequestId: upstream,
        outcome: "rejected",
      },
      { event: "upstream_completed", requestId: id },
      { event: "request_completed", requestId: id },
    ]);
    expect(records[1]).not.toHaveProperty("downstreamRequestId");
    expect(JSON.stringify(records)).not.toContain(secrets[12]);
  });

  it("never inspects circular or unexpected thrown values", async () => {
    const sink = vi.spyOn(console, "error").mockImplementation(() => undefined);
    const circular = {
      self: undefined as unknown,
      cause: new AggregateError([new Error(secrets.join("\n"))], secrets.join("\n")),
      get stack() {
        throw new Error("Stack must not be accessed");
      },
      get message() {
        throw new Error("Message must not be accessed");
      },
    };
    circular.self = circular;
    const response = await handleRequest(() => {
      throw circular;
    }, validate);
    expect(response.status).toBe(500);
    for (const secret of secrets) expect(JSON.stringify(sink.mock.calls)).not.toContain(secret);
  });

  it.each([false, true])(
    "drops context for detached work after completion (failed=%s)",
    async (failed) => {
      const sink = vi.spyOn(console, "error").mockImplementation(() => undefined);
      const restart = deferred();
      let detached: Promise<void> | undefined;
      const result = await handleRequest(() => {
        detached = restart.promise.then(() =>
          reportRequestFailure("spring_api", "UPSTREAM_UNREACHABLE"),
        );
        if (failed) throw null;
        return new Response("successful");
      }, validate);
      restart.resolve();
      await detached;
      reportRequestFailure("spring_api", "UPSTREAM_UNREACHABLE");
      expect(result.status).toBe(failed ? 500 : 200);
      expect(sink).toHaveBeenCalledTimes(1);
    },
  );

  it("blocks raw framework logs inside request work while preserving unrelated logging", async () => {
    const errors = vi.spyOn(console, "error").mockImplementation(() => undefined);
    const warnings = vi.spyOn(console, "warn").mockImplementation(() => undefined);
    const restore = installRequestConsoleGuard();
    try {
      const afterResponse = deferred();
      let detached: Promise<void> | undefined;
      await handleRequest(async () => {
        detached = afterResponse.promise.then(() => console.warn(secrets[1]));
        await Promise.resolve();
        console.error(new Error(secrets[0]));
        console.error(secrets[3]);
        console.warn(secrets[2]);
        return new Response(undefined, { status: 503 });
      }, validate);
      afterResponse.resolve();
      await detached;
      console.warn("outside request");
      expect(warnings.mock.calls).toEqual([["outside request"]]);
      expect(errors.mock.calls.map(([line]) => JSON.parse(String(line)))).toMatchObject([
        { code: "FRAMEWORK_ERROR" },
        { code: "SERVER_RESPONSE_FAILED", status: 503 },
      ]);
      for (const secret of secrets) expect(JSON.stringify(errors.mock.calls)).not.toContain(secret);
    } finally {
      restore();
    }
  });

  it("does not serialize extra object fields", () => {
    const sink = vi.spyOn(console, "error").mockImplementation(() => undefined);
    const diagnostic = {
      event: "browser_error",
      operation: "route_boundary",
      code: "RENDER_FAILED",
      ignored: secrets,
    } satisfies Diagnostic & { ignored: string[] };
    writeDiagnostic(diagnostic);
    expect(JSON.parse(String(sink.mock.calls[0]?.[0]))).toEqual({
      event: "browser_error",
      operation: "route_boundary",
      code: "RENDER_FAILED",
      errorCategory: "RENDER_FAILED",
      level: "WARN",
      outcome: "failed",
      service: "finwallet-browser",
      timestamp: expect.any(String),
    });
  });

  it("returns a safe configuration failure even when the log sink throws", async () => {
    vi.spyOn(console, "error").mockImplementation(() => {
      throw new Error("log sink unavailable");
    });
    const handler = vi.fn(() => new Response("should not run"));
    const response = await handleRequest(handler, () => {
      throw new Error(secrets.join("\n"));
    });
    expect(response.status).toBe(500);
    expect(response.headers.get("x-request-id")).toBeTruthy();
    expect(await response.text()).toContain("This page didn't load");
    expect(handler).not.toHaveBeenCalled();
  });
});

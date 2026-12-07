import { afterEach, describe, expect, it, vi } from "vitest";
import { reportBrowserFailure } from "./diagnostics";

afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
});

describe("browser diagnostics", () => {
  it.each([true, false])("keeps diagnostics local in development=%s", (development) => {
    vi.stubEnv("DEV", development);
    const captureException = vi.fn();
    const preview = vi.fn();
    vi.stubGlobal("__lovableEvents", { captureException });
    vi.stubGlobal("__lovableReportRuntimeError", preview);
    const sink = vi.spyOn(console, "error").mockImplementation(() => undefined);

    reportBrowserFailure();

    expect(captureException).not.toHaveBeenCalled();
    expect(preview).not.toHaveBeenCalled();
    expect(sink).toHaveBeenCalledTimes(development ? 1 : 0);
    if (development) {
      expect(JSON.parse(String(sink.mock.calls[0]?.[0]))).toEqual({
        event: "browser_error",
        operation: "route_boundary",
        code: "RENDER_FAILED",
        timestamp: expect.any(String),
        level: "WARN",
        service: "finwallet-browser",
        outcome: "failed",
        errorCategory: "RENDER_FAILED",
      });
    }
  });
});

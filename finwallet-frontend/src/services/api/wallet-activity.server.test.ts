import { getCookie, setResponseHeader } from "@tanstack/react-start/server";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { readWalletActivity } from "./wallet-activity.server";

import { openSession } from "./session-store.server";

vi.mock("@tanstack/react-start/server", () => ({
  getCookie: vi.fn(),
  setResponseHeader: vi.fn(),
}));

let sessionVersion: string;
const fetchSpring = vi.fn<typeof fetch>();
const payload = {
  items: [
    {
      reference: "DEP-1",
      direction: "INCOMING",
      amount: 1050,
      currency: "MYR",
      status: "COMPLETED",
      description: null,
      createdAt: "2026-11-18T10:00:00.123456+08:00",
      operationType: "DEPOSIT",
    },
  ],
  page: 1,
  size: 10,
  hasNext: false,
};

beforeEach(() => {
  vi.stubEnv("FINWALLET_API_BASE_URL", "https://spring.test/api");
  vi.stubGlobal("fetch", fetchSpring);
  const session = openSession({
    accessToken: "private.jwt.value",
    accessExpiry: Date.now() + 60_000,
    refreshToken: "A".repeat(43),
    refreshExpiry: Date.now() + 600_000,
    userId: 1,
    email: "one@example.test",
  })!;
  sessionVersion = session.version;
  vi.mocked(getCookie).mockReturnValue(session.handle);
});

afterEach(() => {
  vi.resetAllMocks();
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
});

describe("Spring wallet activity", () => {
  it("forwards only pagination and the session cookie credential and projects the response", async () => {
    fetchSpring.mockResolvedValueOnce(
      Response.json({
        ...payload,
        items: [{ ...payload.items[0], accessToken: "private.jwt.value" }],
      }),
    );

    expect(
      await readWalletActivity({
        sessionVersion,
        page: 1,
        size: 10,
        type: "DEPOSIT",
        userId: 99,
        walletId: 99,
      }),
    ).toEqual({
      ok: true,
      data: payload,
    });
    expect(getCookie).toHaveBeenCalledWith("finwallet_session");
    expect(setResponseHeader).toHaveBeenCalledWith("Cache-Control", "no-store");
    expect(fetchSpring).toHaveBeenCalledExactlyOnceWith(
      "https://spring.test/api/wallets/me/activity?page=1&size=10&type=DEPOSIT",
      expect.objectContaining({
        method: "GET",
        headers: expect.objectContaining({ Authorization: "Bearer private.jwt.value" }),
      }),
    );
  });

  it.each([
    { page: -1, size: 20 },
    { page: 0, size: 101 },
    { page: 2147483648, size: 10 },
  ])("rejects invalid pagination without calling Spring (case %#)", async (input) => {
    expect(await readWalletActivity({ ...input, sessionVersion })).toMatchObject({
      ok: false,
      status: 400,
    });
    expect(fetchSpring).not.toHaveBeenCalled();
  });

  it("requires an authenticated session", async () => {
    vi.mocked(getCookie).mockReturnValue(undefined);
    expect(await readWalletActivity({ sessionVersion, page: 0, size: 10 })).toMatchObject({
      ok: false,
      status: 401,
    });
    expect(fetchSpring).not.toHaveBeenCalled();
  });

  it.each([400, 401, 403, 500])(
    "handles HTTP %s without exposing upstream errors",
    async (status) => {
      fetchSpring.mockResolvedValueOnce(
        Response.json({ message: "private exception" }, { status }),
      );
      const result = await readWalletActivity({ sessionVersion, page: 0, size: 10 });
      expect(result).toMatchObject({ ok: false, status });
      expect(JSON.stringify(result)).not.toContain("private exception");
    },
  );

  it("retains all rows when a valid activity amount needs a string", async () => {
    const exact = {
      ...payload,
      items: [
        payload.items[0],
        { ...payload.items[0], reference: "DEP-2", amount: "9223372036854775807" },
      ],
    };
    fetchSpring.mockResolvedValueOnce(Response.json(exact));
    expect(await readWalletActivity({ page: 1, size: 10, sessionVersion })).toEqual({
      ok: true,
      data: exact,
    });
  });

  it("rejects the whole activity response when a row contains fractionally rounded data", async () => {
    const raw = JSON.stringify({
      ...payload,
      items: [
        payload.items[0],
        { ...payload.items[0], reference: "DEP-2", amount: "fraction-value" },
      ],
    }).replace('"fraction-value"', "9007199254740991.0001");
    fetchSpring.mockResolvedValueOnce(
      new Response(raw, { headers: { "Content-Type": "application/json" } }),
    );
    expect(await readWalletActivity({ page: 1, size: 10, sessionVersion })).toMatchObject({
      ok: false,
      status: 502,
    });
  });

  it("distinguishes network and malformed response errors", async () => {
    fetchSpring.mockRejectedValueOnce(new Error("connection refused"));
    fetchSpring.mockResolvedValueOnce(Response.json({ items: [] }));
    expect(await readWalletActivity({ sessionVersion, page: 0, size: 10 })).toMatchObject({
      ok: false,
      status: 0,
    });
    expect(await readWalletActivity({ sessionVersion, page: 0, size: 10 })).toMatchObject({
      ok: false,
      status: 502,
    });
  });
});

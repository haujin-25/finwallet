import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { deleteCookie, getCookie, setCookie } from "@tanstack/react-start/server";
import {
  authenticatedSession,
  endSession,
  readSession,
  registerAccount,
  startSession,
} from "./auth-session.server";

import { readMyWallet } from "./wallet.server";
import { readWalletActivity } from "./wallet-activity.server";

vi.mock("@tanstack/react-start/server", () => ({
  getCookie: vi.fn(),
  setCookie: vi.fn(),
  deleteCookie: vi.fn(),
  setResponseHeader: vi.fn(),
}));

const fetchSpring = vi.fn<typeof fetch>();
const credentials = { email: "test+wallet@example.com", password: "test password" };

const now = 1_800_000_000_000;
const oldRefresh = "A".repeat(43);
const rotatedRefresh = "B".repeat(43);
const profile = { id: 1, email: credentials.email, fullName: "Synthetic Wallet", status: "ACTIVE" };
const wallet = {
  walletId: 1,
  currency: "MYR",
  balance: 100,
  reservedBalance: 0,
  availableBalance: 100,
  status: "ACTIVE",
};

function tokenFor(email: string, userId: number, seconds = 15) {
  return `header.${btoa(JSON.stringify({ sub: email, userId, exp: Math.floor(Date.now() / 1000) + seconds })).replace(/=+$/, "")}.signature`;
}

function issued(refresh = oldRefresh, email = credentials.email, userId = 1, age = 300) {
  return Response.json(
    { accessToken: tokenFor(email, userId), tokenType: "Bearer", expiresIn: 15 },
    {
      headers: {
        "Set-Cookie": `finwallet_refresh=${refresh}; Path=/api/auth; Max-Age=${age}; Secure; HttpOnly; SameSite=Strict`,
      },
    },
  );
}

async function signIn(age = 300) {
  fetchSpring.mockResolvedValueOnce(issued(oldRefresh, credentials.email, 1, age));
  expect(await startSession(credentials)).toEqual({ ok: true, data: null });
  const handle = vi.mocked(setCookie).mock.calls.at(-1)?.[1];
  vi.mocked(getCookie).mockReturnValue(handle);
  fetchSpring.mockResolvedValueOnce(Response.json(profile));
  const result = await readSession();
  if (!result.ok || !result.data) throw new Error("Synthetic session failed");
  return result.data.sessionVersion;
}

beforeEach(() => {
  vi.stubEnv("FINWALLET_API_BASE_URL", "https://spring.test/api");
  vi.stubGlobal("fetch", fetchSpring);
  vi.spyOn(Date, "now").mockReturnValue(now);
});

afterEach(() => {
  vi.restoreAllMocks();
  vi.resetAllMocks();
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
});

describe("Spring authentication", () => {
  it("registers at the users endpoint and preserves the duplicate email error", async () => {
    fetchSpring.mockResolvedValueOnce(new Response("Email already registered", { status: 409 }));
    const data = { ...credentials, fullName: "Test Wallet" };

    expect(await registerAccount(data)).toEqual({
      ok: false,
      status: 409,
      message: "Email already registered",
    });
    expect(fetchSpring).toHaveBeenCalledWith(
      "https://spring.test/api/users/register",
      expect.objectContaining({ method: "POST", body: JSON.stringify(data) }),
    );
    expect(setCookie).not.toHaveBeenCalled();
  });

  it.each([
    [400, "password: size must be between 8 and 72"],
    [401, "Invalid email or password"],
    [403, "Account is suspended"],
  ])("preserves Spring's %i error without starting a session", async (status, message) => {
    fetchSpring.mockResolvedValueOnce(new Response(message, { status }));
    const result =
      status === 400
        ? await registerAccount({ ...credentials, fullName: "Test Wallet" })
        : await startSession(credentials);
    expect(result).toEqual({ ok: false, status, message });
    expect(setCookie).not.toHaveBeenCalled();
  });

  it("returns a generic message for an unexpected credential-bearing upstream error", async () => {
    fetchSpring.mockResolvedValueOnce(
      Response.json(
        { message: "Failure parsing secret-password for synthetic@example.test" },
        { status: 400 },
      ),
    );
    expect(await startSession(credentials)).toEqual({
      ok: false,
      status: 400,
      message: "Something went wrong. Please try again.",
    });
    expect(setCookie).not.toHaveBeenCalled();
  });

  it("rejects an invalid success response without writing a session", async () => {
    fetchSpring.mockResolvedValueOnce(Response.json({ accessToken: null }));
    expect(await startSession(credentials)).toMatchObject({ ok: false, status: 502 });
    expect(setCookie).not.toHaveBeenCalled();
  });

  it("keeps upstream tokens out of cookies and RPC results", async () => {
    vi.stubEnv("NODE_ENV", "production");
    const version = await signIn();
    expect(setCookie).toHaveBeenCalledExactlyOnceWith(
      "finwallet_session",
      expect.stringMatching(/^[a-f0-9-]{36}$/),
      expect.objectContaining({ httpOnly: true, sameSite: "lax", secure: true, maxAge: 300 }),
    );
    expect(JSON.stringify(vi.mocked(setCookie).mock.calls)).not.toContain(oldRefresh);
    expect(vi.mocked(setCookie).mock.calls[0]?.[1]).not.toBe(version);
  });

  it("does not accept unrelated or invalid upstream cookies", async () => {
    const response = issued();
    response.headers.set("Set-Cookie", "unrelated=secret; HttpOnly");
    fetchSpring.mockResolvedValueOnce(response);
    expect(await startSession(credentials)).toMatchObject({ ok: false, status: 502 });
    expect(setCookie).not.toHaveBeenCalled();
  });

  it("rotates once across concurrent wallet and activity reads without sending any cookie updates", async () => {
    const version = await signIn();
    vi.spyOn(Date, "now").mockReturnValue(now + 16_000);
    let finish!: (response: Response) => void;
    fetchSpring.mockReturnValueOnce(
      new Promise((resolve) => {
        finish = resolve;
      }),
    );
    const first = readMyWallet(version);
    const second = readWalletActivity({ page: 0, size: 10, sessionVersion: version });
    expect(
      fetchSpring.mock.calls.filter(([url]) => String(url).endsWith("/auth/refresh")),
    ).toHaveLength(1);
    expect(fetchSpring).toHaveBeenLastCalledWith(
      "https://spring.test/api/auth/refresh",
      expect.objectContaining({
        method: "POST",
        headers: expect.objectContaining({
          Cookie: `finwallet_refresh=${oldRefresh}`,
          "X-FinWallet-CSRF": "1",
        }),
      }),
    );
    fetchSpring
      .mockResolvedValueOnce(Response.json(wallet))
      .mockResolvedValueOnce(Response.json({ items: [], page: 0, size: 10, hasNext: false }));
    finish(issued(rotatedRefresh));
    expect(await first).toEqual({ ok: true, data: wallet });
    expect((await second).ok).toBe(true);
    expect(authenticatedSession(version)?.credentials.refreshToken).toBe(rotatedRefresh);
    expect(setCookie).toHaveBeenCalledTimes(1);
  });

  it("stops renewing on Spring's generic invalid, expired, revoked or reused refresh response", async () => {
    const version = await signIn();
    vi.spyOn(Date, "now").mockReturnValue(now + 16_000);
    fetchSpring.mockResolvedValueOnce(new Response("Invalid refresh credentials", { status: 401 }));
    expect(await readMyWallet(version)).toMatchObject({ ok: false, status: 401 });
    expect(await readMyWallet(version)).toMatchObject({ ok: false, status: 401 });
    expect(fetchSpring).toHaveBeenCalledTimes(3);
  });

  it("ends a locally expired session without sending the refresh token", async () => {
    const version = await signIn(20);
    vi.spyOn(Date, "now").mockReturnValue(now + 21_000);
    expect(await readMyWallet(version)).toMatchObject({ ok: false, status: 401 });
    expect(fetchSpring).toHaveBeenCalledTimes(2);
  });

  it("returns temporary failure without replaying a token whose rotation outcome is unknown", async () => {
    const version = await signIn();
    vi.spyOn(Date, "now").mockReturnValue(now + 16_000);
    fetchSpring.mockRejectedValueOnce(new Error("connection closed"));
    expect(await readMyWallet(version)).toMatchObject({ ok: false, status: 503 });
    expect(await readMyWallet(version)).toMatchObject({ ok: false, status: 503 });
    expect(fetchSpring).toHaveBeenCalledTimes(3);
  });

  it("retries a read at most once if its access token expires during the request", async () => {
    const version = await signIn();
    fetchSpring.mockImplementationOnce(async () => {
      vi.spyOn(Date, "now").mockReturnValue(now + 16_000);
      return new Response(null, { status: 401 });
    });
    fetchSpring.mockResolvedValueOnce(issued(rotatedRefresh));
    fetchSpring.mockResolvedValueOnce(new Response(null, { status: 401 }));
    expect(await readMyWallet(version)).toMatchObject({ ok: false, status: 401 });
    expect(await readMyWallet(version)).toMatchObject({ ok: false, status: 401 });
    expect(fetchSpring).toHaveBeenCalledTimes(5);
  });

  it.each([401, 403])(
    "does not refresh after a current access token is rejected with %s",
    async (status) => {
      const version = await signIn();
      fetchSpring.mockResolvedValueOnce(new Response(null, { status }));
      expect(await readMyWallet(version)).toMatchObject({ ok: false, status });
      expect(fetchSpring).toHaveBeenCalledTimes(3);
    },
  );

  it.each(["logout", "switch"])("discards a rotation in flight during %s", async (action) => {
    const version = await signIn();
    vi.spyOn(Date, "now").mockReturnValue(now + 16_000);
    let finish!: (response: Response) => void;
    fetchSpring.mockReturnValueOnce(
      new Promise((resolve) => {
        finish = resolve;
      }),
    );
    const pending = readMyWallet(version);
    if (action === "switch") {
      const email = "other@example.test";
      fetchSpring.mockResolvedValueOnce(issued("C".repeat(43), email, 2));
      fetchSpring.mockResolvedValueOnce(new Response(null, { status: 204 }));
      expect(await startSession({ ...credentials, email })).toEqual({ ok: true, data: null });
      vi.mocked(getCookie).mockReturnValue(vi.mocked(setCookie).mock.calls.at(-1)?.[1]);
    } else {
      fetchSpring.mockResolvedValueOnce(new Response(null, { status: 204 }));
      expect(await endSession()).toEqual({ backendRevocationConfirmed: true });
      expect(await endSession()).toEqual({ backendRevocationConfirmed: null });
      expect(deleteCookie).toHaveBeenCalledWith(
        "finwallet_session",
        expect.objectContaining({ httpOnly: true }),
      );
    }
    expect(fetchSpring).toHaveBeenLastCalledWith(
      "https://spring.test/api/auth/logout",
      expect.objectContaining({
        method: "POST",
        headers: expect.objectContaining({
          Cookie: `finwallet_refresh=${oldRefresh}`,
          "X-FinWallet-CSRF": "1",
        }),
      }),
    );
    finish(issued(rotatedRefresh));
    expect(await pending).toMatchObject({ ok: false, status: 401 });
    expect(await readMyWallet(version)).toMatchObject({ ok: false, status: 401 });
    expect(setCookie).toHaveBeenCalledTimes(action === "switch" ? 2 : 1);
  });

  it("signs out locally when Spring revocation cannot be confirmed", async () => {
    const version = await signIn();
    fetchSpring.mockRejectedValueOnce(new Error("network unavailable"));
    expect(await endSession()).toEqual({ backendRevocationConfirmed: false });
    expect(await readMyWallet(version)).toMatchObject({ ok: false, status: 401 });
    expect(deleteCookie).toHaveBeenCalled();
  });
});

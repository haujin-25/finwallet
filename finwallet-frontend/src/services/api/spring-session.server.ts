import { z } from "zod";
import { reportRequestFailure } from "@/lib/request-diagnostics.server";
import { springRequest, springResult, type Result } from "./spring-client.server";

const refreshCookie = "finwallet_refresh";
const opaqueToken = /^[A-Za-z0-9_-]{43}$/;
const loginResponse = z.object({
  accessToken: z.string().regex(/^[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+$/),
  tokenType: z.literal("Bearer"),
  expiresIn: z.number().int().positive().max(900),
});
const accessClaims = z.object({
  sub: z.string().email().max(255),
  userId: z.number().int().safe().positive(),
  exp: z.number().int().safe().positive(),
});
export type Credentials = {
  accessToken: string;
  accessExpiry: number;
  refreshToken: string;
  refreshExpiry: number;
  email: string;
  userId: number;
};

function claimsFromSpring(token: string) {
  try {
    const payload = token.split(".")[1] ?? "";
    const bytes = Uint8Array.from(atob(payload.replace(/-/g, "+").replace(/_/g, "/")), (char) =>
      char.charCodeAt(0),
    );
    return accessClaims.parse(JSON.parse(new TextDecoder().decode(bytes)));
  } catch {
    return null;
  }
}

function readRefreshCookie(headers: Headers, authPath: string, secure: boolean) {
  const cookies = headers.getSetCookie?.() ?? [headers.get("set-cookie") ?? ""];
  const matching = cookies.filter((cookie) => cookie.startsWith(refreshCookie + "="));
  if (matching.length !== 1) return null;
  const [pair = "", ...attributes] = matching[0]?.split(";").map((part) => part.trim()) ?? [];
  const token = pair.slice(refreshCookie.length + 1);
  const attribute = new Map(
    attributes.map((part) => {
      const [name, ...value] = part.split("=");
      return [name?.toLowerCase(), value.join("=")];
    }),
  );
  const age = attribute.get("max-age") ?? "";
  if (
    !opaqueToken.test(token) ||
    attribute.get("path") !== authPath ||
    attribute.get("samesite")?.toLowerCase() !== "strict" ||
    !attribute.has("httponly") ||
    (secure && !attribute.has("secure")) ||
    !/^\d{1,6}$/.test(age) ||
    Number(age) < 1 ||
    Number(age) > 604800
  )
    return null;
  return { token, expires: Date.now() + Number(age) * 1000 };
}

const cookieHeaders = (token: string) => ({
  Cookie: `${refreshCookie}=${token}`,
  "X-FinWallet-CSRF": "1",
  Accept: "application/json",
});

type AuthOperation =
  | { kind: "login"; input: { email: string; password: string } }
  | { kind: "refresh"; token: string };

export async function obtainCredentials(operation: AuthOperation): Promise<Result<Credentials>> {
  const response = await springRequest("/auth/" + operation.kind, {
    method: "POST",
    headers:
      operation.kind === "login"
        ? { "Content-Type": "application/json", Accept: "application/json, text/plain" }
        : cookieHeaders(operation.token),
    ...(operation.kind === "login" && { body: JSON.stringify(operation.input) }),
  });
  const parsed = await springResult(response, loginResponse, 200);
  if (!parsed.ok) return parsed;

  const upstream = new URL(process.env["FINWALLET_API_BASE_URL"] ?? "");
  const cookie =
    response &&
    readRefreshCookie(
      response.headers,
      upstream.pathname.replace(/\/+$/, "") + "/auth",
      upstream.protocol === "https:",
    );
  const claims = claimsFromSpring(parsed.data.accessToken);
  if (!cookie || !claims) {
    reportRequestFailure("spring_api", "UPSTREAM_INVALID_RESPONSE", 200);
    return {
      ok: false,
      status: 502,
      message: "FinWallet returned an invalid authentication response.",
    };
  }
  return {
    ok: true,
    data: {
      accessToken: parsed.data.accessToken,
      accessExpiry: Math.min(claims.exp * 1000, Date.now() + parsed.data.expiresIn * 1000),
      refreshToken: cookie.token,
      refreshExpiry: cookie.expires,
      email: claims.sub,
      userId: claims.userId,
    },
  };
}

export async function revokeSpringSession(token: string): Promise<boolean> {
  const response = await springRequest("/auth/logout", {
    method: "POST",
    headers: cookieHeaders(token),
  });
  if (response?.status === 204) return true;
  reportRequestFailure("spring_api", "AUTH_LOGOUT_UNCONFIRMED", response?.status);
  return false;
}

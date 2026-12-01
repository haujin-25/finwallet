import {
  getCookie,
  setCookie,
  deleteCookie,
  setResponseHeader,
} from "@tanstack/react-start/server";
import { z } from "zod";
import type { LoginRequest, RegisterRequest } from "@/types";
import { isReleaseRuntime } from "@/config/upstream.server";
import { spring, type Result } from "./spring-client.server";
import { obtainCredentials, revokeSpringSession } from "./spring-session.server";
import {
  closeSession,
  findSession,
  openSession,
  sessionEnded,
  withSession,
} from "./session-store.server";

const sessionCookie = "finwallet_session";
const cookieOptions = () =>
  ({
    path: "/",
    httpOnly: true,
    sameSite: "lax",
    secure: isReleaseRuntime(process.env, import.meta.env.PROD),
  }) as const;

const springUser = z.object({
  id: z.number().int().safe().positive(),
  email: z.string(),
  fullName: z.string(),
  status: z.string(),
});

export async function registerAccount(input: RegisterRequest): Promise<Result<null>> {
  setResponseHeader("Cache-Control", "no-store");
  const result = await spring("/users/register", springUser, input);
  return result.ok ? { ok: true, data: null } : result;
}

export async function startSession(input: LoginRequest): Promise<Result<null>> {
  setResponseHeader("Cache-Control", "no-store");
  const previous = findSession(getCookie(sessionCookie));
  const result = await obtainCredentials({ kind: "login", input });
  if (!result.ok) return result;
  if (result.data.email !== input.email.trim().toLowerCase()) {
    await revokeSpringSession(result.data.refreshToken);
    return {
      ok: false,
      status: 502,
      message: "FinWallet returned an invalid authentication response.",
    };
  }
  if (previous && findSession(previous.handle) !== previous) {
    await revokeSpringSession(result.data.refreshToken);
    return { ok: false, status: 409, message: "The session changed. Sign in again." };
  }
  if (previous) closeSession(previous);
  const session = openSession(result.data);
  if (previous) await revokeSpringSession(previous.credentials.refreshToken);
  if (!session) {
    await revokeSpringSession(result.data.refreshToken);
    return {
      ok: false,
      status: 503,
      message: "Sign-in is temporarily unavailable. Try again shortly.",
    };
  }
  setCookie(sessionCookie, session.handle, {
    ...cookieOptions(),
    maxAge: Math.max(1, Math.floor((result.data.refreshExpiry - Date.now()) / 1000)),
  });
  return { ok: true, data: null };
}

export function authenticatedSession(version: string | undefined) {
  const session = findSession(getCookie(sessionCookie));
  return session?.version === version ? session : undefined;
}

export async function readSession() {
  setResponseHeader("Cache-Control", "no-store");
  const session = findSession(getCookie(sessionCookie));
  if (!session) return { ok: true, data: null } as const;

  const result = await withSession(session, true, (credentials) =>
    spring(
      `/users/email/${encodeURIComponent(credentials.email)}`,
      springUser,
      undefined,
      credentials.accessToken,
    ),
  );
  if (!result.ok) {
    if (result.status === 403 || result.status === 404) closeSession(session);
    return result;
  }
  const user = result.data;
  if (
    user.id !== session.credentials.userId ||
    user.email !== session.credentials.email ||
    user.status !== "ACTIVE"
  ) {
    closeSession(session);
    return sessionEnded;
  }
  return { ok: true, data: { ...user, sessionVersion: session.version } } as const;
}

export async function endSession(): Promise<{ backendRevocationConfirmed: boolean | null }> {
  setResponseHeader("Cache-Control", "no-store");
  const session = findSession(getCookie(sessionCookie));
  if (session) closeSession(session);
  deleteCookie(sessionCookie, cookieOptions());
  return {
    backendRevocationConfirmed: session
      ? await revokeSpringSession(session.credentials.refreshToken)
      : null,
  };
}

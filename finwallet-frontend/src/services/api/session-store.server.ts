import { reportRequestFailure } from "@/lib/request-diagnostics.server";
import { obtainCredentials, type Credentials } from "./spring-session.server";
import type { Result } from "./spring-client.server";

type Session = {
  handle: string;
  version: string;
  credentials: Credentials;
  renewal?: Promise<Result<Credentials>>;
  renewalUncertain?: boolean;
  retryAfter?: number;
};

const sessions = new Map<string, Session>();
const maxSessions = 4096;

export const sessionEnded = {
  ok: false,
  status: 401,
  message: "Your session has ended. Sign in again.",
} as const;

const renewalUnavailable = {
  ok: false,
  status: 503,
  message: "Session renewal could not be confirmed. Sign in again if the problem persists.",
} as const;

export function findSession(handle: string | undefined): Session | undefined {
  if (!handle) return undefined;
  const session = sessions.get(handle);
  if (session && Date.now() >= session.credentials.refreshExpiry) {
    closeSession(session);
    return undefined;
  }
  return session;
}

export function openSession(credentials: Credentials): Session | undefined {
  for (const handle of sessions.keys()) findSession(handle);
  if (sessions.size >= maxSessions) return undefined;
  const session = { handle: crypto.randomUUID(), version: crypto.randomUUID(), credentials };
  sessions.set(session.handle, session);
  return session;
}

export function closeSession(session: Session): void {
  sessions.delete(session.handle);
}

async function rotate(session: Session): Promise<Result<Credentials>> {
  const previous = session.credentials;
  const result = await obtainCredentials({ kind: "refresh", token: previous.refreshToken });
  if (findSession(session.handle) !== session) return sessionEnded;
  if (
    result.ok &&
    result.data.userId === previous.userId &&
    result.data.email === previous.email &&
    result.data.refreshToken !== previous.refreshToken
  ) {
    session.credentials = {
      ...result.data,
      refreshExpiry: Math.min(result.data.refreshExpiry, previous.refreshExpiry),
    };
    return { ok: true, data: session.credentials };
  }
  if (!result.ok && (result.status === 401 || result.status === 403)) {
    closeSession(session);
    return sessionEnded;
  }
  if (!result.ok && result.status === 429) {
    // Spring's rate-limit filter rejects before any token rotation.
    session.retryAfter = Date.now() + 30_000;
  } else {
    // The provider may have rotated the token before the response was lost.
    // Never retry that credential and inadvertently trigger reuse detection.
    session.renewalUncertain = true;
  }
  reportRequestFailure(
    "spring_api",
    "AUTH_REFRESH_UNCONFIRMED",
    result.ok ? 200 : result.status || undefined,
  );
  return renewalUnavailable;
}

async function access(session: Session): Promise<Result<Credentials>> {
  if (findSession(session.handle) !== session) return sessionEnded;
  if (session.renewal) return session.renewal;
  if (Date.now() < session.credentials.accessExpiry) return { ok: true, data: session.credentials };
  if (session.renewalUncertain || Date.now() < (session.retryAfter ?? 0)) return renewalUnavailable;
  session.renewal = rotate(session).finally(() => {
    delete session.renewal;
  });
  return session.renewal;
}

export async function withSession<T>(
  session: Session,
  safeRead: boolean,
  request: (credentials: Credentials) => Promise<Result<T>>,
): Promise<Result<T>> {
  const previouslyExpired = Date.now() >= session.credentials.accessExpiry;
  const credential = await access(session);
  if (!credential.ok) return credential;
  if (findSession(session.handle) !== session) return sessionEnded;
  const result = await request(credential.data);
  if (findSession(session.handle) !== session) {
    return safeRead
      ? sessionEnded
      : { ok: false, status: 0, message: "FinWallet could not confirm the transfer." };
  }
  if (!result.ok && result.status === 401) {
    if (safeRead && !previouslyExpired && Date.now() >= credential.data.accessExpiry) {
      const renewed = await access(session);
      if (!renewed.ok) return renewed;
      if (findSession(session.handle) !== session) return sessionEnded;
      const retried = await request(renewed.data);
      if (findSession(session.handle) !== session) return sessionEnded;
      if (!retried.ok && retried.status === 401 && session.credentials === renewed.data) {
        closeSession(session);
      }
      return retried;
    }
    if (session.credentials === credential.data && Date.now() < credential.data.accessExpiry) {
      closeSession(session);
    }
  }
  return result;
}

import type { z } from "zod";
import { isReleaseRuntime, springApiUrl } from "@/config/upstream.server";
import { reportRequestFailure, reportUpstreamCompletion } from "@/lib/request-diagnostics.server";

import { withTrace } from "@/lib/tracing.server";

import { parseSpringJson } from "./monetary-contract";

const genericError = "Something went wrong. Please try again.";
const publicMessages = new Set([
  "Email already registered",
  "Invalid email or password",
  "Account is suspended",
  "Account is closed",
  "Authentication required",
  "Access denied",
  "Try again later",
  "Cannot transfer money to your own wallet",
  "Sender wallet not found",
  "Sender wallet is not active",
  "Recipient wallet is not active",
  "Idempotency key already used for a different transfer",
  "email: Email is required",
  "email: Invalid email format",
  "email: must not be blank",
  "email: must be a well-formed email address",
  "email: size must be between 0 and 255",
  "password: Password is required",
  "password: must not be blank",
  "password: size must be between 8 and 72",
  "fullName: must not be blank",
  "fullName: size must be between 0 and 100",
]);

async function publicErrorMessage(response: Response): Promise<string> {
  const type = response.headers.get("content-type") ?? "";
  let message: unknown;
  if (type.includes("application/json")) {
    const body: unknown = await response.json().catch(() => null);
    if (body && typeof body === "object" && "message" in body) message = body.message;
  } else if (type.startsWith("text/plain")) {
    message = await response.text().catch(() => null);
  }
  if (typeof message !== "string") return genericError;
  const parts = message.split("; ");
  return parts.every((part) => publicMessages.has(part)) ? message : genericError;
}

export type Result<T> = { ok: true; data: T } | { ok: false; status: number; message: string };

export async function springRequest(path: string, options: RequestInit): Promise<Response | null> {
  const baseUrl = springApiUrl(process.env, isReleaseRuntime(process.env, import.meta.env.PROD));
  const started = performance.now();
  return withTrace("spring_api", undefined, async () => {
    try {
      // Spring lacks a BFF service principal. Continue to link by its response ID.
      const headers = new Headers(options.headers);
      const traceHeaders = ["traceparent", "tracestate", "baggage"];
      const removeTraceContext = traceHeaders.some((name) => headers.has(name));
      if (removeTraceContext) {
        for (const name of traceHeaders) headers.delete(name);
      }
      const response = await fetch(baseUrl + path, {
        ...options,
        ...(removeTraceContext && { headers }),
        redirect: "error",
        signal: AbortSignal.timeout(10_000),
      });
      reportUpstreamCompletion(response, started);
      return response;
    } catch {
      reportRequestFailure("spring_api", "UPSTREAM_UNREACHABLE");
      return null;
    }
  });
}

export async function springResult<T>(
  response: Response | null,
  schema: z.ZodType<T>,
  expectedStatus?: number,
): Promise<Result<T>> {
  if (!response) {
    return {
      ok: false,
      status: 0,
      message: "Can't reach the FinWallet server. Try again shortly.",
    };
  }
  if (!response.ok) {
    if (response.status >= 500) {
      reportRequestFailure("spring_api", "UPSTREAM_SERVER_ERROR", response.status);
      return { ok: false, status: response.status, message: genericError };
    }
    return { ok: false, status: response.status, message: await publicErrorMessage(response) };
  }
  if (expectedStatus !== undefined && response.status !== expectedStatus) {
    reportRequestFailure("spring_api", "UPSTREAM_INVALID_RESPONSE", response.status);
    return { ok: false, status: 502, message: "FinWallet returned an unexpected status." };
  }
  try {
    return { ok: true, data: schema.parse(parseSpringJson(await response.text())) };
  } catch {
    reportRequestFailure("spring_api", "UPSTREAM_INVALID_RESPONSE", response.status);
    return { ok: false, status: 502, message: "FinWallet returned an invalid response." };
  }
}

export async function spring<T>(
  path: string,
  schema: z.ZodType<T>,
  body?: object,
  token?: string,
  expectedStatus?: number,
): Promise<Result<T>> {
  const response = await springRequest(path, {
    method: body ? "POST" : "GET",
    headers: {
      Accept: "application/json, text/plain",
      ...(body && { "Content-Type": "application/json" }),
      ...(token && { Authorization: `Bearer ${token}` }),
    },
    ...(body && { body: JSON.stringify(body) }),
  });
  return springResult(response, schema, expectedStatus);
}

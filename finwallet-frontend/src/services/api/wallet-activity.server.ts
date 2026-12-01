import { setResponseHeader } from "@tanstack/react-start/server";
import { positiveSen } from "./monetary-contract";
import { z } from "zod";
import { walletActivityTypes, type WalletActivityPage } from "@/types";
import { authenticatedSession } from "./auth-session.server";
import { withSession } from "./session-store.server";
import { spring, type Result } from "./spring-client.server";

const integer = z.number().int().safe();
const pagination = z.object({
  page: integer.nonnegative().max(2_147_483_647),
  size: integer.min(1).max(100),
  type: z.enum(walletActivityTypes).optional(),
  sessionVersion: z.string().uuid(),
});
const item = z.object({
  reference: z.string().min(1),
  direction: z.enum(["INCOMING", "OUTGOING"]),
  amount: positiveSen,
  currency: z.literal("MYR"),
  status: z.enum(["COMPLETED", "PENDING", "FAILED"]),
  description: z.string().nullable(),
  createdAt: z.string().datetime({ offset: true }),
  operationType: z.enum(["TRANSFER", "REVERSAL", "DEPOSIT", "WITHDRAWAL", "REFUND"]),
});
const response: z.ZodType<WalletActivityPage> = z.object({
  items: z.array(item),
  page: integer.nonnegative(),
  size: integer.min(1).max(100),
  hasNext: z.boolean(),
});

export async function readWalletActivity(input: unknown): Promise<Result<WalletActivityPage>> {
  setResponseHeader("Cache-Control", "no-store");

  const parsed = pagination.safeParse(input);
  if (!parsed.success) {
    return { ok: false, status: 400, message: "That wallet activity page is unavailable." };
  }
  const { page, size, type, sessionVersion } = parsed.data;
  const session = authenticatedSession(sessionVersion);
  if (!session) return { ok: false, status: 401, message: "Sign in to view your wallet activity." };
  const result = await withSession(session, true, ({ accessToken }) =>
    spring(
      `/wallets/me/activity?page=${page}&size=${size}${type ? `&type=${type}` : ""}`,
      response,
      undefined,
      accessToken,
      200,
    ),
  );
  if (result.ok) return result;

  const messages: Record<number, string> = {
    0: "Could not reach FinWallet. Try again shortly.",
    400: "That wallet activity page is unavailable.",
    401: "Your session has ended. Sign in again.",
    403: "You do not have permission to view wallet activity.",
  };
  return {
    ok: false,
    status: result.status,
    message: messages[result.status] ?? "We couldn't load wallet activity. Try again shortly.",
  };
}

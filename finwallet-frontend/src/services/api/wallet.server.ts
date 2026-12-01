import { setResponseHeader } from "@tanstack/react-start/server";
import { z } from "zod";
import type { CurrentWallet } from "@/types";
import { authenticatedSession } from "./auth-session.server";
import { withSession } from "./session-store.server";
import { spring, type Result } from "./spring-client.server";

import { walletSen } from "./monetary-contract";
const walletResponse: z.ZodType<CurrentWallet> = z
  .object({
    walletId: z.number().int().safe().positive(),
    currency: z.literal("MYR"),
    balance: walletSen,
    status: z.enum(["ACTIVE", "FROZEN", "SUSPENDED", "CLOSED"]),
    reservedBalance: walletSen,
    availableBalance: walletSen,
  })
  .refine(
    ({ balance, reservedBalance, availableBalance }) =>
      BigInt(balance) === BigInt(reservedBalance) + BigInt(availableBalance),
  );

export async function readMyWallet(version: string): Promise<Result<CurrentWallet>> {
  setResponseHeader("Cache-Control", "no-store");
  const session = authenticatedSession(version);
  if (!session) return { ok: false, status: 401, message: "Sign in to view your wallet." };

  const result = await withSession(session, true, ({ accessToken }) =>
    spring("/wallets/me", walletResponse, undefined, accessToken),
  );
  if (result.ok) return result;

  const messages: Record<number, string> = {
    0: "Could not reach FinWallet. Try again shortly.",
    401: "Your session has ended. Sign in again.",
    403: "You do not have permission to view this wallet.",
    404: "There is no wallet associated with your account.",
    503: "The wallet service is temporarily unavailable. Try again shortly.",
  };
  return {
    ok: false,
    status: result.status,
    message: messages[result.status] ?? "We couldn't load your wallet. Try again shortly.",
  };
}

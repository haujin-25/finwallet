import type { WalletActivityType } from "@/types";
import { createServerFn } from "@tanstack/react-start";
import { readWalletActivity } from "./wallet-activity.server";

export const getWalletActivity = createServerFn({ method: "GET" })
  .inputValidator(
    (input: {
      page: number;
      size: number;
      type?: WalletActivityType | undefined;
      sessionVersion: string;
    }) => input,
  )
  .handler(({ data }) => readWalletActivity(data));

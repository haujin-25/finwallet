import { env } from "@/config/env";
import type {
  Paginated,
  Transaction,
  TransactionListParams,
  WalletActivityPage,
  WalletActivityType,
} from "@/types";
import { mockTransactions } from "../mock/mock-transactions";
import { getWalletActivity } from "./wallet-activity-rpc";
import { ApiError } from "./api-error";
import { apiClient } from "./client";

export const transactionService = {
  async getWalletActivity(
    page: number,
    size: number,
    type: WalletActivityType | undefined,
    sessionVersion: string,
    signal?: AbortSignal,
  ): Promise<WalletActivityPage> {
    const result = await getWalletActivity({
      data: { page, size, type, sessionVersion },
      ...(signal && { signal }),
    });
    if (!result.ok) throw new ApiError(result.status, result.message);
    return result.data;
  },

  list(params: TransactionListParams = {}): Promise<Paginated<Transaction>> {
    return env.useMockApi
      ? mockTransactions.list(params)
      : apiClient.get<Paginated<Transaction>>("/transactions", { query: { ...params } });
  },

  get(id: string): Promise<Transaction> {
    return env.useMockApi
      ? mockTransactions.get(id)
      : apiClient.get<Transaction>(`/transactions/${encodeURIComponent(id)}`);
  },
};

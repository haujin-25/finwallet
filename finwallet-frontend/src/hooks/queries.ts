import { queryOptions } from "@tanstack/react-query";
import { ApiError, authService, transactionService, userService, walletService } from "@/services";
import type { TransactionListParams, WalletActivityType } from "@/types";

export const queryKeys = {
  currentUser: ["auth", "me"] as const,
  wallet: ["wallet", "me"] as const,
  walletSummary: (days: number) => ["wallet", "summary", days] as const,
  transactions: ["transactions"] as const,
  currentWallet: (userId: string, sessionVersion: string) =>
    ["wallet", "me", userId, sessionVersion] as const,
  walletActivity: (userId: string, sessionVersion: string) =>
    ["transactions", "activity", userId, sessionVersion] as const,
  transactionList: (params: TransactionListParams) => ["transactions", "list", params] as const,
  transaction: (id: string) => ["transactions", "detail", id] as const,
  notificationPreferences: ["user", "notification-preferences"] as const,
};

export const currentUserQuery = () =>
  queryOptions({
    queryKey: queryKeys.currentUser,
    queryFn: () => authService.getCurrentUser(),
    staleTime: 5 * 60 * 1000,
    refetchOnWindowFocus: false,
    retry: false,
  });

export const walletQuery = () =>
  queryOptions({
    queryKey: queryKeys.wallet,
    queryFn: () => walletService.getDemoWallet(),
    staleTime: 30_000,
  });

const financialFreshnessMs = 5000;
const pendingPollMs = 5000;

export function isFinancialAccessError(error: unknown): boolean {
  return error instanceof ApiError && (error.status === 401 || error.status === 403);
}

export const currentWalletQuery = (userId: string, sessionVersion: string) =>
  queryOptions({
    queryKey: queryKeys.currentWallet(userId, sessionVersion),
    queryFn: ({ signal }) => walletService.getMyWallet(sessionVersion, signal),
    staleTime: financialFreshnessMs,
    retry: false,
  });

export const walletSummaryQuery = (days = 30) =>
  queryOptions({
    queryKey: queryKeys.walletSummary(days),
    queryFn: () => walletService.getSummary(days),
    staleTime: 30_000,
  });

export const walletActivityQuery = (
  userId: string,
  page: number,
  size: number,
  type: WalletActivityType | undefined,
  sessionVersion: string,
) =>
  queryOptions({
    queryKey: [...queryKeys.walletActivity(userId, sessionVersion), page, size, type],
    queryFn: ({ signal }) =>
      transactionService.getWalletActivity(page, size, type, sessionVersion, signal),
    staleTime: financialFreshnessMs,
    refetchInterval: ({ state }) =>
      state.fetchStatus === "idle" &&
      !isFinancialAccessError(state.error) &&
      state.data?.items.some((item) => item.status === "PENDING")
        ? pendingPollMs
        : false,
    refetchIntervalInBackground: false,
    retry: false,
  });

export const transactionListQuery = (params: TransactionListParams) =>
  queryOptions({
    queryKey: queryKeys.transactionList(params),
    queryFn: () => transactionService.list(params),
    staleTime: 30_000,
  });

export const recentTransactionsQuery = (pageSize = 5) =>
  transactionListQuery({ page: 1, pageSize });

export const transactionQuery = (id: string) =>
  queryOptions({
    queryKey: queryKeys.transaction(id),
    queryFn: () => transactionService.get(id),
    retry: false,
  });

export const notificationPreferencesQuery = () =>
  queryOptions({
    queryKey: queryKeys.notificationPreferences,
    queryFn: () => userService.getNotificationPreferences(),
  });

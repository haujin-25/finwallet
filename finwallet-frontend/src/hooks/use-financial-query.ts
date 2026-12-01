import {
  useQueryClient,
  type QueryClient,
  type QueryFilters,
  type UseQueryResult,
} from "@tanstack/react-query";
import { useRouter } from "@tanstack/react-router";
import { useEffect } from "react";
import { ApiError } from "@/services";
import type { SessionUser } from "@/services/api/auth.service";
import { isFinancialAccessError, queryKeys } from "./queries";

// A request sent before a confirmed mutation may return a pre-mutation snapshot.
export async function invalidateFinancialQuery(client: QueryClient, filters: QueryFilters) {
  await client.cancelQueries(filters);
  await client.invalidateQueries(filters, { cancelRefetch: false });
}

export function useFinancialFocusRefresh(query: Pick<UseQueryResult, "isStale" | "refetch">) {
  const { isStale, refetch } = query;
  useEffect(() => {
    function refreshWhenFocused() {
      if (document.visibilityState === "visible" && isStale) {
        void refetch({ cancelRefetch: false });
      }
    }
    window.addEventListener("focus", refreshWhenFocused);
    return () => window.removeEventListener("focus", refreshWhenFocused);
  }, [isStale, refetch]);
}

export function useFinancialAccessError(error: unknown, sessionVersion: string): boolean {
  const queryClient = useQueryClient();
  const router = useRouter();
  useEffect(() => {
    if (!(error instanceof ApiError) || error.status !== 401) return;
    const current = queryClient.getQueryData<SessionUser | null>(queryKeys.currentUser);
    if (current && "sessionVersion" in current && current.sessionVersion !== sessionVersion) return;
    const redirect = router.state.location.href;
    queryClient.clear();
    void router.navigate({ to: "/login", search: { redirect }, replace: true });
  }, [error, queryClient, router, sessionVersion]);
  return isFinancialAccessError(error);
}

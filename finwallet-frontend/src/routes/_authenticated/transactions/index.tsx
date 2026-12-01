import { useQuery, useQueryClient, useSuspenseQuery } from "@tanstack/react-query";
import { createFileRoute, redirect, useNavigate, useRouterState } from "@tanstack/react-router";
import { SearchX } from "lucide-react";
import { useCallback, useEffect, useRef } from "react";
import { EmptyState } from "@/components/common/empty-state";
import { PageHeader } from "@/components/common/page-header";
import { PageSkeleton } from "@/components/common/page-skeleton";
import { RouteError, RouteNotFound } from "@/components/common/route-boundaries";
import {
  TransactionFilters,
  type TransactionFilterValues,
} from "@/components/transactions/transaction-filters";
import { TransactionPagination } from "@/components/transactions/transaction-pagination";
import { TransactionTable } from "@/components/transactions/transaction-table";
import { WalletActivityList } from "@/components/transactions/wallet-activity-list";
import { Button } from "@/components/ui/button";
import { DEMO_MODE } from "@/config/demo";
import {
  invalidateFinancialQuery,
  useFinancialAccessError,
  useFinancialFocusRefresh,
} from "@/hooks/use-financial-query";
import { queryKeys, transactionListQuery, walletActivityQuery } from "@/hooks/queries";
import { ApiError } from "@/services";
import { cn } from "@/lib/utils";
import { WALLET_ACTIVITY_LABEL } from "@/utils/labels";
import {
  walletActivityTypes,
  type TransactionListParams,
  type TransactionStatus,
  type TransactionType,
  type WalletActivityType,
  type WalletActivityPage,
} from "@/types";

const PAGE_SIZE = 10;
const TYPES: TransactionType[] = ["DEPOSIT", "TRANSFER_IN", "TRANSFER_OUT"];
const STATUSES: TransactionStatus[] = ["COMPLETED", "PENDING", "FAILED"];
const DATE = /^\d{4}-\d{2}-\d{2}$/;

interface TransactionsSearch extends Omit<TransactionFilterValues, "type"> {
  type?: WalletActivityType | undefined;
  page?: number | undefined;
}

function toParams(search: TransactionsSearch): TransactionListParams {
  return {
    page: search.page ?? 1,
    pageSize: PAGE_SIZE,
    search: search.q,
    type: TYPES.includes(search.type as TransactionType)
      ? (search.type as TransactionType)
      : undefined,
    status: search.status,
    from: search.from,
    to: search.to,
  };
}

export const Route = createFileRoute("/_authenticated/transactions/")({
  validateSearch: (search: Record<string, unknown>): TransactionsSearch => {
    const page = Number(search["page"]);
    return {
      q:
        typeof search["q"] === "string" && search["q"].trim()
          ? search["q"].trim().slice(0, 80)
          : undefined,
      type: (DEMO_MODE ? TYPES : walletActivityTypes).includes(search["type"] as TransactionType)
        ? (search["type"] as WalletActivityType)
        : undefined,
      status: STATUSES.includes(search["status"] as TransactionStatus)
        ? (search["status"] as TransactionStatus)
        : undefined,
      from:
        typeof search["from"] === "string" && DATE.test(search["from"])
          ? search["from"]
          : undefined,
      to: typeof search["to"] === "string" && DATE.test(search["to"]) ? search["to"] : undefined,
      page:
        Number.isSafeInteger(page) && page > 1 && (DEMO_MODE || page - 1 <= 2_147_483_647)
          ? page
          : undefined,
    };
  },
  loaderDeps: ({ search }) => search,
  head: () => ({
    meta: [
      { title: "Transactions — FinWallet" },
      {
        name: "description",
        content: "Search and filter your full FinWallet transaction history.",
      },
      { property: "og:title", content: "Transactions — FinWallet" },
      {
        property: "og:description",
        content: "Search and filter your full FinWallet transaction history.",
      },
      { property: "og:type", content: "website" },
      { name: "twitter:card", content: "summary" },
    ],
  }),
  loader: async ({ context: { queryClient, user }, deps, location }) => {
    if (DEMO_MODE) {
      await queryClient.ensureQueryData(transactionListQuery(toParams(deps)));
      return undefined;
    }

    const page = (deps.page ?? 1) - 1;
    await queryClient
      .fetchQuery(
        walletActivityQuery(
          user.id,
          page,
          PAGE_SIZE,
          deps.type,
          "sessionVersion" in user ? user.sessionVersion : "",
        ),
      )
      .catch((error: unknown) => {
        if (error instanceof ApiError && error.status === 401) {
          queryClient.clear();
          throw redirect({ to: "/login", search: { redirect: location.href }, replace: true });
        }
        throw error;
      });
    return undefined;
  },
  pendingComponent: PageSkeleton,
  errorComponent: RouteError,
  notFoundComponent: () => <RouteNotFound />,
  component: DEMO_MODE ? TransactionsPage : LiveTransactionsPage,
});

function LiveTransactionsPage() {
  const { user } = Route.useRouteContext();
  const search = Route.useSearch();
  const navigate = useNavigate({ from: "/transactions/" });
  const queryClient = useQueryClient();
  const sessionVersion = "sessionVersion" in user ? user.sessionVersion : "";
  const options = walletActivityQuery(
    user.id,
    (search.page ?? 1) - 1,
    PAGE_SIZE,
    search.type,
    sessionVersion,
  );
  const query = useQuery(options);
  const rejected = useFinancialAccessError(query.error, sessionVersion);
  useFinancialFocusRefresh(query);
  const scope = JSON.stringify(options.queryKey);
  const previous = useRef<{ scope: string; data: WalletActivityPage }>(undefined);
  const history = query.data;

  useEffect(() => {
    if (!history || rejected) return;
    const prior = previous.current;
    previous.current = { scope, data: history };
    if (prior?.scope !== scope || prior.data === history) return;
    const pending = new Set(
      prior.data.items.filter((item) => item.status === "PENDING").map((item) => item.reference),
    );
    if (history.items.some((item) => item.status !== "PENDING" && pending.has(item.reference))) {
      void invalidateFinancialQuery(queryClient, {
        queryKey: queryKeys.currentWallet(user.id, sessionVersion),
        exact: true,
      });
    }
  }, [history, queryClient, rejected, scope, sessionVersion, user.id]);

  const loading = useRouterState({ select: (state) => state.status === "pending" });
  if (rejected)
    return query.error instanceof ApiError && query.error.status === 401 ? null : (
      <p role="alert">You do not have permission to view wallet activity.</p>
    );
  if (!history) return <PageSkeleton />;

  return (
    <div className="space-y-6 animate-rise">
      <PageHeader
        title="Transactions"
        description="Deposits, withdrawals, transfers, reversals, and refunds in your wallet."
      />
      <section
        className={cn("rounded-2xl border bg-card shadow-card", loading && "opacity-60")}
        aria-busy={loading || query.isFetching}
      >
        <div className="flex flex-wrap items-center justify-between gap-3 border-b p-4 sm:px-6">
          <label className="flex items-center gap-2 text-sm font-medium">
            Transaction type
            <select
              className="rounded-md border bg-background px-3 py-2 text-sm"
              value={search.type ?? ""}
              onChange={(event) => {
                const type = event.currentTarget.value as WalletActivityType | "";
                void navigate({ search: { type: type || undefined }, replace: true });
              }}
            >
              <option value="">All types</option>
              {walletActivityTypes.map((type) => (
                <option value={type} key={type}>
                  {WALLET_ACTIVITY_LABEL[type]}
                </option>
              ))}
            </select>
          </label>
          <Button
            variant="outline"
            disabled={loading}
            onClick={() => void query.refetch({ cancelRefetch: false })}
          >
            Refresh
          </Button>
        </div>
        {query.isRefetchError && (
          <p className="border-b px-4 py-3 text-sm text-muted-foreground sm:px-6" role="status">
            Activity could not be refreshed. Showing the last confirmed results.
          </p>
        )}
        <WalletActivityList
          history={history}
          onPage={(page) =>
            void navigate({ search: { type: search.type, page: page > 1 ? page : undefined } })
          }
        />
      </section>
    </div>
  );
}

function TransactionsPage() {
  const search = Route.useSearch();
  const navigate = useNavigate({ from: "/transactions/" });
  const { data } = useSuspenseQuery(transactionListQuery(toParams(search)));
  const loading = useRouterState({ select: (s) => s.status === "pending" });

  const onFilter = useCallback(
    (patch: Partial<TransactionFilterValues>) =>
      navigate({ search: (prev) => ({ ...prev, ...patch, page: undefined }), replace: true }),
    [navigate],
  );

  return (
    <div className="space-y-6 animate-rise">
      <PageHeader title="Transactions" description="Every deposit and transfer in your wallet." />

      <section className="rounded-2xl border bg-card shadow-card">
        <div className="border-b p-4 sm:p-6">
          <TransactionFilters
            value={{ ...search, type: toParams(search).type }}
            onChange={onFilter}
          />
        </div>
        <div className={cn("transition-opacity", loading && "opacity-60")}>
          {data.data.length === 0 ? (
            <EmptyState
              icon={SearchX}
              title="No transactions match"
              description="Try a different search term, or clear the filters to see everything."
            />
          ) : (
            <TransactionTable transactions={data.data} />
          )}
        </div>
        {data.meta.total > 0 && (
          <TransactionPagination
            meta={data.meta}
            onPage={(page) =>
              navigate({ search: (prev) => ({ ...prev, page: page > 1 ? page : undefined }) })
            }
          />
        )}
      </section>
    </div>
  );
}

import { ArrowLeftRight, ChevronLeft, ChevronRight } from "lucide-react";
import { EmptyState } from "@/components/common/empty-state";
import { Button } from "@/components/ui/button";
import type { WalletActivityItem, WalletActivityPage, WalletActivityType } from "@/types";
import { formatDateTime } from "@/utils/date";
import { WALLET_ACTIVITY_LABEL } from "@/utils/labels";
import { formatMoney } from "@/utils/money";
import { StatusBadge } from "./status-badge";
import { TransactionIcon } from "./transaction-icon";

function activityType(item: WalletActivityItem): WalletActivityType {
  if (item.operationType !== "TRANSFER") return item.operationType;
  return item.direction === "INCOMING" ? "TRANSFER_IN" : "TRANSFER_OUT";
}

export function WalletActivityList({
  history,
  onPage,
}: {
  history: WalletActivityPage;
  onPage: (page: number) => void;
}) {
  const page = history.page + 1;

  return (
    <>
      {history.items.length === 0 ? (
        <EmptyState
          icon={ArrowLeftRight}
          title="No transactions on this page"
          description="Change the filter or choose another page to see more activity."
        />
      ) : (
        <ul className="divide-y" aria-label="Wallet activity">
          {history.items.map((item) => {
            const type = activityType(item);
            const incoming = item.direction === "INCOMING";
            return (
              <li key={item.reference} className="flex gap-3 p-4 sm:px-6">
                <TransactionIcon type={type} />
                <div className="grid min-w-0 flex-1 gap-2 sm:grid-cols-[minmax(0,1fr)_auto]">
                  <div className="min-w-0 space-y-1 text-sm">
                    <p className="break-words font-semibold">{WALLET_ACTIVITY_LABEL[type]}</p>
                    {(type === "REVERSAL" || type === "REFUND") && (
                      <p className="text-muted-foreground">{incoming ? "Incoming" : "Outgoing"}</p>
                    )}
                    {item.description && (
                      <p className="break-words text-muted-foreground">{item.description}</p>
                    )}
                    <p className="break-all font-mono text-xs text-muted-foreground">
                      {item.reference}
                    </p>
                    <time className="text-xs text-muted-foreground" dateTime={item.createdAt}>
                      {formatDateTime(item.createdAt)}
                    </time>
                  </div>
                  <div className="flex items-center gap-2 sm:flex-col sm:items-end">
                    <span
                      className={
                        item.status === "COMPLETED"
                          ? `font-semibold tabular ${incoming ? "text-success" : "text-foreground"}`
                          : "tabular text-muted-foreground"
                      }
                    >
                      {formatMoney(item.amount, item.currency, {
                        sign:
                          item.status === "COMPLETED" ? (incoming ? "credit" : "debit") : "none",
                      })}
                    </span>
                    <StatusBadge status={item.status} />
                  </div>
                </div>
              </li>
            );
          })}
        </ul>
      )}
      {(page > 1 || history.hasNext) && (
        <nav
          className="flex items-center justify-end gap-2 border-t px-6 py-4"
          aria-label="Pagination"
        >
          <Button
            variant="ghost"
            size="icon"
            disabled={page <= 1}
            aria-label="Previous page"
            onClick={() => onPage(page - 1)}
          >
            <ChevronLeft />
          </Button>
          <span className="text-sm tabular text-muted-foreground" aria-current="page">
            Page {page}
          </span>
          <Button
            variant="ghost"
            size="icon"
            disabled={!history.hasNext}
            aria-label="Next page"
            onClick={() => onPage(page + 1)}
          >
            <ChevronRight />
          </Button>
        </nav>
      )}
    </>
  );
}

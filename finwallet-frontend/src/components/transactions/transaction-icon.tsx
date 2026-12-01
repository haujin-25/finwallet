import { ArrowDownLeft, ArrowUpRight, Minus, Plus, RotateCcw, Undo2 } from "lucide-react";
import { cn } from "@/lib/utils";
import type { WalletActivityType } from "@/types";

const STYLE: Record<WalletActivityType, { icon: typeof Plus; className: string }> = {
  WITHDRAWAL: { icon: Minus, className: "bg-secondary text-primary" },
  REVERSAL: { icon: RotateCcw, className: "bg-secondary text-primary" },
  REFUND: { icon: Undo2, className: "bg-accent text-accent-foreground" },
  DEPOSIT: { icon: Plus, className: "bg-accent text-accent-foreground" },
  TRANSFER_IN: { icon: ArrowDownLeft, className: "bg-success-soft text-success" },
  TRANSFER_OUT: { icon: ArrowUpRight, className: "bg-secondary text-primary" },
};

export function TransactionIcon({
  type,
  className,
}: {
  type: WalletActivityType;
  className?: string | undefined;
}) {
  const { icon: Icon, className: tone } = STYLE[type];
  return (
    <span
      className={cn(
        "inline-flex size-9 shrink-0 items-center justify-center rounded-xl",
        tone,
        className,
      )}
    >
      <Icon className="size-4" />
    </span>
  );
}

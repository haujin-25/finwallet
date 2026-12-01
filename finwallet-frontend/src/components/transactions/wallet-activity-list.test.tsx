import { fireEvent, render, screen, within } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import type { WalletActivityPage } from "@/types";
import { WalletActivityList } from "./wallet-activity-list";

const deposit = {
  reference: "DEP-1",
  direction: "INCOMING",
  amount: 1050,
  currency: "MYR",
  status: "COMPLETED",
  description: "Local funding",
  createdAt: "2026-11-18T10:00:00Z",
  operationType: "DEPOSIT",
} as const;
const history: WalletActivityPage = {
  items: [
    deposit,
    {
      ...deposit,
      reference: "WDR-1",
      operationType: "WITHDRAWAL",
      direction: "OUTGOING",
      status: "PENDING",
    },
    {
      ...deposit,
      reference: "WDR-2",
      operationType: "REFUND",
      direction: "OUTGOING",
      status: "FAILED",
    },
  ],
  page: 1,
  size: 3,
  hasNext: true,
};

describe("Wallet activity list", () => {
  it("shows the posted deposit and leaves pending and failed amounts unsigned", () => {
    render(<WalletActivityList history={history} onPage={vi.fn()} />);
    const [completed, pending, failed] = screen.getAllByRole("listitem");
    expect(within(completed!).getByText("+RM 10.50")).toBeInTheDocument();
    expect(within(completed!).getByText("Deposit")).toBeInTheDocument();
    expect(within(completed!).getByText("Completed")).toBeInTheDocument();
    expect(within(completed!).getByText("Local funding")).toBeInTheDocument();
    expect(within(pending!).getByText("Withdrawal")).toBeInTheDocument();
    expect(within(pending!).getByText("Pending")).toBeInTheDocument();
    expect(within(pending!).getByText("RM 10.50")).toBeInTheDocument();
    expect(within(failed!).getByText("Refund")).toBeInTheDocument();
    expect(within(failed!).getByText("Failed")).toBeInTheDocument();
    expect(within(failed!).getByText("RM 10.50")).toBeInTheDocument();
  });

  it("uses the zero-based server page and hasNext for navigation", () => {
    const onPage = vi.fn();
    render(<WalletActivityList history={history} onPage={onPage} />);
    expect(screen.getByText("Page 2")).toHaveAttribute("aria-current", "page");
    fireEvent.click(screen.getByRole("button", { name: "Previous page" }));
    fireEvent.click(screen.getByRole("button", { name: "Next page" }));
    expect(onPage.mock.calls).toEqual([[1], [3]]);
  });

  it("disables Next on a nonempty final page", () => {
    const onPage = vi.fn();
    render(<WalletActivityList history={{ ...history, hasNext: false }} onPage={onPage} />);
    expect(screen.getByText("Deposit")).toBeInTheDocument();
    const next = screen.getByRole("button", { name: "Next page" });
    expect(next).toBeDisabled();
    fireEvent.click(next);
    expect(onPage).not.toHaveBeenCalled();
  });

  it.each([
    ["REVERSAL", "INCOMING", "Reversal", "Incoming", "+RM 10.50"],
    ["REVERSAL", "OUTGOING", "Reversal", "Outgoing", "−RM 10.50"],
    ["REFUND", "INCOMING", "Refund", "Incoming", "+RM 10.50"],
    ["REFUND", "OUTGOING", "Refund", "Outgoing", "−RM 10.50"],
  ] as const)(
    "renders a completed %s in the %s direction",
    (operationType, direction, label, directionLabel, amount) => {
      render(
        <WalletActivityList
          history={{ ...history, items: [{ ...deposit, operationType, direction }] }}
          onPage={vi.fn()}
        />,
      );
      const item = within(screen.getByRole("listitem"));
      expect(item.getByText(label)).toBeInTheDocument();
      expect(item.getByText(directionLabel)).toBeInTheDocument();
      expect(item.getByText(amount)).toBeInTheDocument();
      expect(item.getByText("Completed")).toBeInTheDocument();
    },
  );

  it("can return from an empty page", () => {
    render(
      <WalletActivityList history={{ ...history, items: [], hasNext: false }} onPage={vi.fn()} />,
    );
    expect(screen.getByText("No transactions on this page")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Next page" })).toBeDisabled();
    expect(screen.getByRole("button", { name: "Previous page" })).toBeEnabled();
  });
});

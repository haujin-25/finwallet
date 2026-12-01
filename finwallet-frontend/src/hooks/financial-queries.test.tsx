import { QueryClient, QueryClientProvider, useQuery } from "@tanstack/react-query";
import { act, renderHook } from "@testing-library/react";
import type { ReactNode } from "react";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { ApiError, authService, transactionService, walletService } from "@/services";
import type { WalletActivityPage } from "@/types";
import { currentWalletQuery, walletActivityQuery } from "./queries";
import { invalidateFinancialQuery, useFinancialFocusRefresh } from "./use-financial-query";

function activity(status: "PENDING" | "COMPLETED", page = 0): WalletActivityPage {
  return {
    items: [
      {
        reference: "DEP-test",
        operationType: "DEPOSIT",
        direction: "INCOMING",
        description: null,
        currency: "MYR",
        amount: 500,
        createdAt: "2026-11-24T00:00:00Z",
        status,
      },
    ],
    page,
    size: 10,
    hasNext: false,
  };
}

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((done) => {
    resolve = done;
  });
  return { promise, resolve };
}

const options = () => walletActivityQuery("1", 0, 10, undefined, "session-a");

function setup() {
  const client = new QueryClient();
  const rendered = renderHook(
    () => {
      const query = useQuery(options());
      useFinancialFocusRefresh(query);
      return query;
    },
    {
      wrapper: ({ children }: { children: ReactNode }) => (
        <QueryClientProvider client={client}>{children}</QueryClientProvider>
      ),
    },
  );
  return { ...rendered, client };
}

async function elapse(ms = 0) {
  await act(async () => vi.advanceTimersByTimeAsync(ms));
}

beforeEach(() => {
  vi.useFakeTimers();
  vi.spyOn(document, "visibilityState", "get").mockReturnValue("visible");
});
afterEach(() => {
  vi.restoreAllMocks();
  vi.useRealTimers();
});

it("loads once, polls pending results, and stops after settlement", async () => {
  const fetchActivity = vi
    .spyOn(transactionService, "getWalletActivity")
    .mockResolvedValueOnce(activity("PENDING"))
    .mockResolvedValueOnce(activity("COMPLETED"));
  const { result, unmount } = setup();
  await elapse(1);
  expect(result.current.data?.items[0]?.status).toBe("PENDING");
  expect(fetchActivity).toHaveBeenCalledTimes(1);
  await elapse(5000);
  expect(result.current.data?.items[0]?.status).toBe("COMPLETED");
  await elapse(15_000);
  expect(fetchActivity).toHaveBeenCalledTimes(2);
  unmount();
});

it("deduplicates slow timer, focus and manual requests without another auth or wallet call", async () => {
  const slow = deferred<WalletActivityPage>();
  const fetchActivity = vi
    .spyOn(transactionService, "getWalletActivity")
    .mockResolvedValueOnce(activity("PENDING"))
    .mockReturnValueOnce(slow.promise);
  const auth = vi.spyOn(authService, "getCurrentUser");
  const wallet = vi.spyOn(walletService, "getMyWallet");
  const { result, client, unmount } = setup();
  await elapse(5001);

  act(() => {
    window.dispatchEvent(new Event("focus"));
    window.dispatchEvent(new Event("visibilitychange"));
    void result.current.refetch({ cancelRefetch: false });
    void client.fetchQuery(options());
  });
  await elapse(15_000);
  expect(fetchActivity).toHaveBeenCalledTimes(2);
  expect(auth).not.toHaveBeenCalled();
  expect(wallet).not.toHaveBeenCalled();
  slow.resolve(activity("COMPLETED"));
  await elapse(1);
  expect(result.current.data?.items[0]?.status).toBe("COMPLETED");
  unmount();
});

it("pauses polling when hidden, resumes on visibility, and removes timers and listeners", async () => {
  const fetchActivity = vi
    .spyOn(transactionService, "getWalletActivity")
    .mockResolvedValue(activity("PENDING"));
  const { unmount } = setup();
  await elapse(1);
  vi.mocked(Object.getOwnPropertyDescriptor(document, "visibilityState")?.get)?.mockReturnValue(
    "hidden",
  );
  await elapse(15_000);
  window.dispatchEvent(new Event("focus"));
  expect(fetchActivity).toHaveBeenCalledTimes(1);

  vi.mocked(Object.getOwnPropertyDescriptor(document, "visibilityState")?.get)?.mockReturnValue(
    "visible",
  );
  window.dispatchEvent(new Event("visibilitychange"));
  await elapse(1);
  expect(fetchActivity).toHaveBeenCalledTimes(2);
  unmount();
  window.dispatchEvent(new Event("focus"));
  window.dispatchEvent(new Event("visibilitychange"));
  await elapse(15_000);
  expect(fetchActivity).toHaveBeenCalledTimes(2);
});

it("preserves pending data after a temporary failure and recovers on the next poll", async () => {
  vi.spyOn(transactionService, "getWalletActivity")
    .mockResolvedValueOnce(activity("PENDING"))
    .mockRejectedValueOnce(new ApiError(503, "Temporarily unavailable"))
    .mockResolvedValueOnce(activity("COMPLETED"));
  const { result, unmount } = setup();
  await elapse(5001);
  expect(result.current.isRefetchError).toBe(true);
  expect(result.current.data?.items[0]?.status).toBe("PENDING");
  await elapse(5001);
  expect(result.current.isRefetchError).toBe(false);
  expect(result.current.data?.items[0]?.status).toBe("COMPLETED");
  unmount();
});

it("isolates pending responses from different filters, pages, and session versions", async () => {
  const old = deferred<WalletActivityPage>();
  const page = deferred<WalletActivityPage>();
  const fetch = vi
    .spyOn(transactionService, "getWalletActivity")
    .mockReturnValueOnce(old.promise)
    .mockReturnValueOnce(page.promise)
    .mockResolvedValueOnce(activity("COMPLETED"))
    .mockResolvedValueOnce(activity("COMPLETED", 2));
  const client = new QueryClient();
  const original = options();
  const pageTwo = walletActivityQuery("1", 1, 10, undefined, "session-a");
  const filtered = walletActivityQuery("1", 0, 10, "REFUND", "session-a");
  const anotherSession = walletActivityQuery("1", 2, 10, undefined, "session-b");
  const firstRead = client.fetchQuery(original);
  const secondRead = client.fetchQuery(pageTwo);
  await Promise.all([client.fetchQuery(filtered), client.fetchQuery(anotherSession)]);
  page.resolve(activity("PENDING", 1));
  old.resolve(activity("PENDING"));
  await Promise.all([firstRead, secondRead]);
  expect(fetch).toHaveBeenCalledTimes(4);
  expect(client.getQueryData(filtered.queryKey)).toEqual(activity("COMPLETED"));
  expect(client.getQueryData(anotherSession.queryKey)).toEqual(activity("COMPLETED", 2));
  expect(client.getQueryData(pageTwo.queryKey)).toEqual(activity("PENDING", 1));
  client.clear();
});

it("cancels an obsolete in-flight snapshot before targeted invalidation", async () => {
  const slow = deferred<WalletActivityPage>();
  const fetch = vi
    .spyOn(transactionService, "getWalletActivity")
    .mockReturnValueOnce(slow.promise)
    .mockResolvedValueOnce(activity("COMPLETED"));
  const { client, result, unmount } = setup();
  await act(async () => invalidateFinancialQuery(client, { queryKey: options().queryKey }));
  const signal = fetch.mock.calls[0]?.[4];
  expect(signal?.aborted).toBe(true);
  slow.resolve(activity("PENDING"));
  await elapse(1);
  expect(result.current.data?.items[0]?.status).toBe("COMPLETED");
  unmount();
});

it("drops in-flight wallet data on logout even if the underlying request completes", async () => {
  const pending = deferred<Awaited<ReturnType<typeof walletService.getMyWallet>>>();
  const fetch = vi.spyOn(walletService, "getMyWallet").mockReturnValueOnce(pending.promise);
  const client = new QueryClient();
  const key = currentWalletQuery("1", "session-a");
  const read = client.fetchQuery(key).catch(() => null);
  client.clear();
  expect(fetch.mock.calls[0]?.[1]?.aborted).toBe(true);
  pending.resolve({
    walletId: 1,
    currency: "MYR",
    balance: 500,
    reservedBalance: 0,
    availableBalance: 500,
    status: "ACTIVE",
  });
  expect(await read).toBeNull();
  expect(client.getQueryData(key.queryKey)).toBeUndefined();
});

it("cancels an activity read after navigating away when there are no observers left", async () => {
  const slow = deferred<WalletActivityPage>();
  const fetch = vi.spyOn(transactionService, "getWalletActivity").mockReturnValueOnce(slow.promise);
  const { client, unmount } = setup();
  unmount();
  expect(fetch.mock.calls[0]?.[4]?.aborted).toBe(true);
  slow.resolve(activity("PENDING"));
  await elapse(1);
  expect(client.getQueryData(options().queryKey)).toBeUndefined();
});

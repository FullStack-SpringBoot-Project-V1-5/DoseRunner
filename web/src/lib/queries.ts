import {
  keepPreviousData,
  notifyManager,
  useInfiniteQuery,
  useMutation,
  useQuery,
  useQueryClient,
  type InfiniteData,
  type QueryClient,
  type QueryKey,
} from "@tanstack/react-query";
import { useCallback, useRef, useSyncExternalStore } from "react";
import { toast } from "sonner";

import { api, ApiError, isConflict, isUnanswered } from "./api";
import type {
  CustodyLink,
  DeadLetters,
  Drug,
  Eta,
  Mission,
  Order,
  OrderStatus,
  Page,
  PlaceOrder,
  PublicKey,
  Robot,
  Role,
  Stock,
  User,
  Verification,
} from "./contract";
import { isSettled } from "./orders";
import { every } from "./session-state";

/** The services allow 200 requests a minute per user, so the busiest page (orders) polls every 5 seconds. */
const ORDERS_EVERY = 5_000;
const FLEET_EVERY = 2_000;
const PAGE_SIZE = 50;

export const keys = {
  orders: ["orders"] as const,
  order: (id: string) => ["orders", "one", id] as const,
  queue: ["orders", "queue"] as const,
  formulary: ["formulary"] as const,
  stock: ["stock"] as const,
  fleet: ["fleet"] as const,
  custody: (id: string) => ["custody", id] as const,
  users: ["users"] as const,
};

/** True while something on screen cannot be refreshed: an old list must never pass for a current one. */
export function useOutOfDate(): boolean {
  const cache = useQueryClient().getQueryCache();
  return useSyncExternalStore(
    useCallback((notify) => cache.subscribe(notifyManager.batchCalls(notify)), [cache]),
    () =>
      cache
        .findAll({ type: "active" })
        .some(({ state }) => state.data !== undefined && (state.status === "error" || state.fetchStatus === "paused")),
    () => false,
  );
}

export function useOrders(status: OrderStatus, ward: string | null) {
  return useInfiniteQuery({
    queryKey: [...keys.orders, "list", status, ward],
    queryFn: ({ pageParam }) => {
      const query = new URLSearchParams({ status, page: String(pageParam), size: String(PAGE_SIZE) });
      if (ward) query.set("ward", ward);
      return api.get<Page<Order>>(`/orders?${query}`);
    },
    initialPageParam: 0,
    getNextPageParam: (last) => (last.page + 1 < last.totalPages ? last.page + 1 : undefined),
    refetchInterval: every(ORDERS_EVERY),
    placeholderData: keepPreviousData,
  });
}

/** The order as a list last showed it, so its page opens at once and refreshes in place. */
function listedOrder(client: QueryClient, id: string): Order | undefined {
  const lists = client.getQueriesData<InfiniteData<Page<Order>>>({ queryKey: [...keys.orders, "list"] });
  const queued = client.getQueryData<Order[]>(keys.queue) ?? [];
  return lists
    .flatMap(([, data]) => data?.pages.flatMap((page) => page.content) ?? [])
    .concat(queued)
    .filter((order) => order.id === id)
    .sort((a, b) => b.updatedAt.localeCompare(a.updatedAt))[0];
}

export function useOrder(id: string) {
  const client = useQueryClient();
  return useQuery({
    queryKey: keys.order(id),
    queryFn: () => api.get<Order>(`/orders/${encodeURIComponent(id)}`),
    placeholderData: () => listedOrder(client, id),
    refetchInterval: (query) => (query.state.data && isSettled(query.state.data.status) ? false : every(3_000)()),
  });
}

export function useEta(order: Order, enabled: boolean) {
  return useQuery({
    queryKey: [...keys.order(order.id), "eta", order.status],
    queryFn: () => api.get<Eta>(`/orders/${order.id}/eta`),
    enabled: enabled && !isSettled(order.status),
    refetchInterval: every(ORDERS_EVERY),
  });
}

export function useQueue() {
  return useQuery({
    queryKey: keys.queue,
    queryFn: () => api.get<Order[]>("/pharmacy/queue"),
    refetchInterval: every(ORDERS_EVERY),
  });
}

export function useFormulary() {
  return useQuery({
    queryKey: keys.formulary,
    queryFn: () => api.get<Drug[]>("/formulary"),
    staleTime: 5 * 60_000,
  });
}

/** Drug names by code; a code stands in for its name until the formulary has loaded. */
export function useDrugName(): (code: string) => string {
  const { data } = useFormulary();
  return (code) => data?.find((d) => d.code === code)?.name ?? code;
}

export function useStock() {
  return useQuery({
    queryKey: keys.stock,
    queryFn: () => api.get<Stock[]>("/pharmacy/stock"),
    refetchInterval: every(15_000),
  });
}

export function useRobots() {
  return useQuery({
    queryKey: [...keys.fleet, "robots"],
    queryFn: () => api.get<Robot[]>("/fleet/robots"),
    refetchInterval: every(FLEET_EVERY),
  });
}

export function useMissions(enabled: boolean) {
  return useQuery({
    queryKey: [...keys.fleet, "missions"],
    queryFn: () => api.get<Mission[]>("/fleet/missions"),
    refetchInterval: every(FLEET_EVERY),
    enabled,
  });
}

export function useDeadLetters(enabled: boolean) {
  return useQuery({
    queryKey: [...keys.fleet, "dlq"],
    queryFn: () => api.get<DeadLetters>("/fleet/dlq"),
    refetchInterval: every(ORDERS_EVERY),
    enabled,
  });
}

export function useCustodyChain(orderId: string, enabled = true) {
  return useQuery({
    queryKey: [...keys.custody(orderId), "chain"],
    queryFn: () => api.get<CustodyLink[]>(`/custody/orders/${encodeURIComponent(orderId)}`),
    enabled,
  });
}

export function useVerification(orderId: string) {
  return useQuery({
    queryKey: [...keys.custody(orderId), "verify"],
    queryFn: () => api.get<Verification>(`/custody/orders/${encodeURIComponent(orderId)}/verify`),
  });
}

export function usePublicKey() {
  return useQuery({
    queryKey: ["custody", "public-key"],
    queryFn: () => api.get<PublicKey>("/custody/public-key"),
    staleTime: Infinity,
  });
}

export function useUsers() {
  return useQuery({ queryKey: keys.users, queryFn: () => api.get<User[]>("/admin/users") });
}

/** A write that reports its own failure, unless `explain` returns null, and then reloads what it touched. */
function useWrite<Input, Output>(
  send: (input: Input) => Promise<Output>,
  touches: readonly QueryKey[],
  explain: (error: Error) => string | null = (error) => error.message,
) {
  const client = useQueryClient();
  const started = useRef(false);
  const mutation = useMutation({
    mutationFn: send,
    onError: (error) => {
      if (error instanceof ApiError && error.status === 401) return;
      const message = explain(error);
      if (message) toast.error(message);
    },
    onSettled: () => {
      started.current = false;
      return Promise.all(touches.map((queryKey) => client.invalidateQueries({ queryKey })));
    },
  });
  // One at a time. `isPending` alone turns true at the next render, too late for a double-click on a busy computer.
  const mutate: typeof mutation.mutate = (...args) => {
    if (started.current || mutation.isPending) return;
    started.current = true;
    mutation.mutate(...args);
  };
  return { ...mutation, mutate };
}

const ORDER_WRITES = [keys.orders, keys.stock, ["custody"], keys.fleet];

/** Moves an order one step. The service answers 409 when the order is no longer at the step before it. */
const useOrderStep = <Input>(send: (input: Input) => Promise<Order>) =>
  useWrite(send, ORDER_WRITES, (error) => (isConflict(error) ? "This order was already handled" : error.message));

/**
 * The one write that is not safe to repeat: order-service would take the same order twice. When no answer comes back the
 * composer says so itself, for as long as the draft is there.
 */
export const usePlaceOrder = () =>
  useWrite(
    (order: PlaceOrder) => api.post<Order>("/orders", order),
    ORDER_WRITES,
    (error) => (isUnanswered(error) ? null : error.message),
  );

export const useValidateOrder = () => useOrderStep((id: string) => api.post<Order>(`/pharmacy/orders/${id}/validate`));

export const useRejectOrder = () =>
  useOrderStep(({ id, reason }: { id: string; reason: string }) =>
    api.post<Order>(`/pharmacy/orders/${id}/reject`, { reason }),
  );

export type Handover = { id: string; robotId: string };

export const useConfirmPickup = () =>
  useOrderStep(({ id, robotId }: Handover) => api.post<Order>(`/pharmacy/orders/${id}/pickup`, { robotId }));

export const useConfirmDelivery = () =>
  useOrderStep(({ id, robotId }: Handover) => api.post<Order>(`/orders/${id}/delivery`, { robotId }));

export const useUpdateDrug = () =>
  useWrite(({ code, ...drug }: Drug) => api.put<Drug>(`/formulary/${encodeURIComponent(code)}`, drug), [keys.formulary]);

export const useCreateUser = () =>
  useWrite(
    (user: { username: string; password: string; roles: Role[] }) => api.post<User>("/admin/users", user),
    [keys.users],
  );

export const useSetRoles = () =>
  useWrite(
    ({ id, roles }: { id: string; roles: Role[] }) => api.put<User>(`/admin/users/${id}/roles`, { roles }),
    [keys.users],
  );

export const useSetEnabled = () =>
  useWrite(
    ({ id, enabled }: { id: string; enabled: boolean }) => api.patch<User>(`/admin/users/${id}`, { enabled }),
    [keys.users],
  );

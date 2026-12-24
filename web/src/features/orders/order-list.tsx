"use client";

import { AnimatePresence } from "motion/react";
import { useCallback, useEffect, useState } from "react";

import { FilterIcon, OrdersIcon, PlusIcon } from "@/components/icons";
import { useShell } from "@/components/shell/context";
import { PageHeader, Scroll, Toolbar } from "@/components/shell/page";
import { StatusIcon } from "@/components/status-icon";
import { Count, EmptyState, LoadError, SkeletonRows, Tabs } from "@/components/ui/bits";
import { Button } from "@/components/ui/button";
import { Picker } from "@/components/ui/picker";
import { useUrlChoice } from "@/components/ui/use-url-choice";
import type { OrderStatus } from "@/lib/contract";
import { WARD_OPTIONS, WARDS } from "@/lib/hospital";
import { STATUS_LABEL } from "@/lib/orders";
import { useDrugName, useOrders } from "@/lib/queries";
import { OrderRow } from "./order-row";

const VIEWS = {
  // Closest to the ward first: those are the ones a nurse is waiting for.
  active: { label: "Active", statuses: ["PICKED_UP", "ASSIGNED", "VALIDATED", "PLACED"], empty: "No orders in progress" },
  manual: { label: "Manual delivery", statuses: ["MANUAL_DELIVERY"], empty: "Nothing to deliver by hand" },
  delivered: { label: "Delivered", statuses: ["DELIVERED"], empty: "No deliveries yet" },
  rejected: { label: "Rejected", statuses: ["CANCELLED"], empty: "No rejected orders" },
} as const satisfies Record<string, { label: string; statuses: readonly OrderStatus[]; empty: string }>;

type ViewId = keyof typeof VIEWS;
const VIEW_IDS = Object.keys(VIEWS) as ViewId[];
const TABS = VIEW_IDS.map((id) => ({ id, label: VIEWS[id].label }));
const WARD_CODES = WARDS.map((ward) => ward.code);

export function OrderList() {
  const { compose } = useShell();
  const [view, setView] = useUrlChoice("view", VIEW_IDS, "active");
  const [ward, setWard] = useUrlChoice("ward", WARD_CODES, null);

  return (
    <>
      <PageHeader icon={<OrdersIcon />} title="Orders">
        {compose && (
          <Button variant="primary" size="sm" onClick={() => compose(ward ?? undefined)}>
            <PlusIcon /> New order
          </Button>
        )}
      </PageHeader>
      <Toolbar>
        <Tabs label="Order view" tabs={TABS} value={view} onChange={setView} />
        <div className="ml-auto pl-2">
          <Picker options={WARD_OPTIONS} value={ward} onChange={setWard} placeholder="Filter by ward" clearLabel="All wards">
            <Button size="sm" className={ward ? "text-fg" : undefined}>
              <FilterIcon /> {ward ?? "Ward"}
            </Button>
          </Picker>
        </div>
      </Toolbar>
      <Scroll>
        <Groups key={`${view} ${ward}`} view={view} ward={ward} />
      </Scroll>
    </>
  );
}

/** Loads each status on its own, so the counts are the real totals and not the size of one page. */
function Groups({ view, ward }: { view: ViewId; ward: string | null }) {
  const { compose } = useShell();
  const { statuses, empty } = VIEWS[view];
  const [totals, setTotals] = useState<Partial<Record<OrderStatus, number>>>({});
  const nothing = statuses.every((status) => totals[status] === 0);
  const report = useCallback(
    (status: OrderStatus, total: number) => setTotals((old) => ({ ...old, [status]: total })),
    [],
  );

  return (
    <div className="pb-10">
      {statuses.map((status) => (
        <Group
          key={status}
          status={status}
          ward={ward}
          alone={statuses.length === 1}
          onTotal={report}
        />
      ))}
      {nothing && (
        <EmptyState icon={<OrdersIcon />} title={empty}>
          {view === "active" && compose && (
            <Button variant="primary" size="sm" className="mt-3" onClick={() => compose(ward ?? undefined)}>
              New order
            </Button>
          )}
        </EmptyState>
      )}
    </div>
  );
}

function Group({ status, ward, alone, onTotal }: {
  status: OrderStatus;
  ward: string | null;
  alone: boolean;
  onTotal: (status: OrderStatus, total: number) => void;
}) {
  const drugName = useDrugName();
  const { data, error, refetch, hasNextPage, fetchNextPage, isFetchingNextPage } = useOrders(status, ward);
  const total = data?.pages[0]?.totalElements;
  useEffect(() => {
    if (total !== undefined) onTotal(status, total);
  }, [status, total, onTotal]);

  if (!data) {
    if (error) return <LoadError error={error} retry={() => void refetch()} />;
    return <SkeletonRows rows={alone ? 6 : 2} />;
  }
  if (total === 0) return null;

  // Orders move between pages while they are read, so the same one can arrive twice.
  const orders = [...new Map(data.pages.flatMap((page) => page.content).map((order) => [order.id, order])).values()];
  return (
    <section aria-label={STATUS_LABEL[status]} className="pb-2">
      <h2 className="sticky top-0 z-10 bg-panel px-2 pb-1 text-ui font-medium">
        <span className="flex h-9 items-center gap-2.5 rounded-lg bg-raised px-3">
          <StatusIcon status={status} />
          {STATUS_LABEL[status]}
          <Count>{total}</Count>
        </span>
      </h2>
      <ul>
        <AnimatePresence initial={false}>
          {orders.map((order) => (
            <OrderRow key={order.id} order={order} drugName={drugName(order.drugCode)} />
          ))}
        </AnimatePresence>
      </ul>
      {hasNextPage && (
        <div className="flex justify-center pt-2">
          <Button size="sm" busy={isFetchingNextPage} onClick={() => void fetchNextPage()}>
            Show more
          </Button>
        </div>
      )}
    </section>
  );
}

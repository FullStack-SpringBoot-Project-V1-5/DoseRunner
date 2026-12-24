"use client";

import { AnimatePresence } from "motion/react";
import type { KeyboardEvent } from "react";
import { toast } from "sonner";

import { CheckIcon, QueueIcon, RobotIcon } from "@/components/icons";
import { PageHeader, Scroll, Toolbar } from "@/components/shell/page";
import { EmptyState, LoadError, SkeletonRows, Tabs } from "@/components/ui/bits";
import { Button } from "@/components/ui/button";
import { Keys, useDialogFor } from "@/components/ui/overlay";
import { useUrlChoice } from "@/components/ui/use-url-choice";
import { HandoverDialog, RejectDialog } from "@/features/orders/actions";
import { OrderRow } from "@/features/orders/order-row";
import type { Order } from "@/lib/contract";
import { useDrugName, useOrders, useQueue, useValidateOrder } from "@/lib/queries";

export function PharmacyQueue() {
  const [view, setView] = useUrlChoice("view", ["validate", "handover"], "validate");
  const queue = useQueue();
  const assigned = useOrders("ASSIGNED", null);

  return (
    <>
      <PageHeader icon={<QueueIcon />} title="Pharmacy queue" />
      <Toolbar>
        <Tabs
          label="Queue"
          value={view}
          onChange={setView}
          tabs={[
            { id: "validate", label: "To validate", count: queue.data?.length },
            { id: "handover", label: "To hand over", count: assigned.data?.pages[0]?.totalElements },
          ]}
        />
        {view === "validate" && (
          <p className="ml-auto flex items-center gap-2 text-mini whitespace-nowrap text-fg-3 max-lg:hidden">
            <Keys keys={["J"]} /> <Keys keys={["K"]} /> to move, <Keys keys={["V"]} /> validate, <Keys keys={["R"]} /> reject
          </p>
        )}
      </Toolbar>
      <Scroll>
        {view === "validate" ? (
          <Validate orders={queue.data} error={queue.error} retry={() => void queue.refetch()} />
        ) : (
          <HandOver
            orders={assigned.data?.pages.flatMap((page) => page.content)}
            error={assigned.error}
            retry={() => void assigned.refetch()}
          />
        )}
      </Scroll>
    </>
  );
}

interface ListProps {
  orders: Order[] | undefined;
  error: Error | null;
  retry: () => void;
}

function Validate({ orders, error, retry }: ListProps) {
  const drugName = useDrugName();
  const validate = useValidateOrder();
  const rejecting = useDialogFor<Order>();

  if (!orders) return error ? <LoadError error={error} retry={retry} /> : <SkeletonRows />;

  const accept = (order: Order) => {
    validate.mutate(order.id, { onSuccess: () => toast.success(`${drugName(order.drugCode)} validated. Finding a robot.`) });
  };
  const onKey = (order: Order) => (event: KeyboardEvent) => {
    if (event.metaKey || event.ctrlKey || event.altKey) return;
    const key = event.key.toLowerCase();
    if (key === "v") accept(order);
    else if (key === "r") rejecting.show(order);
    else return;
    event.preventDefault();
  };

  return (
    <>
      <ul className="pb-10">
        <AnimatePresence initial={false}>
          {orders.map((order) => (
            <OrderRow key={order.id} order={order} drugName={drugName(order.drugCode)} onKeyDown={onKey(order)}>
              <Button variant="ghost" size="sm" onClick={() => rejecting.show(order)} className="max-sm:hidden">
                Reject
              </Button>
              <Button
                size="sm"
                busy={validate.isPending && validate.variables === order.id}
                // When an order leaves, the next one slides under the pointer. A double-click must not validate it too.
                onClick={(event) => event.detail < 2 && accept(order)}
              >
                Validate
              </Button>
            </OrderRow>
          ))}
        </AnimatePresence>
      </ul>
      {orders.length === 0 && (
        <EmptyState icon={<CheckIcon />} title="All caught up">
          New orders appear here on their own.
        </EmptyState>
      )}
      {rejecting.subject && (
        <RejectDialog
          key={rejecting.opening}
          {...rejecting.props}
          order={rejecting.subject}
          drugName={drugName(rejecting.subject.drugCode)}
        />
      )}
    </>
  );
}

function HandOver({ orders, error, retry }: ListProps) {
  const drugName = useDrugName();
  const handing = useDialogFor<Order>();

  if (!orders) return error ? <LoadError error={error} retry={retry} /> : <SkeletonRows />;

  return (
    <>
      <ul className="pb-10">
        <AnimatePresence initial={false}>
          {orders.map((order) => (
            <OrderRow key={order.id} order={order} drugName={drugName(order.drugCode)}>
              <Button size="sm" onClick={() => handing.show(order)}>
                <RobotIcon /> <span className="max-sm:sr-only">Hand to</span> {order.robotId}
              </Button>
            </OrderRow>
          ))}
        </AnimatePresence>
      </ul>
      {orders.length === 0 && (
        <EmptyState icon={<RobotIcon />} title="No robot is waiting">
          An order moves here as soon as a robot is assigned to it.
        </EmptyState>
      )}
      {handing.subject && (
        <HandoverDialog
          key={handing.opening}
          {...handing.props}
          kind="pickup"
          order={handing.subject}
          drugName={drugName(handing.subject.drugCode)}
        />
      )}
    </>
  );
}

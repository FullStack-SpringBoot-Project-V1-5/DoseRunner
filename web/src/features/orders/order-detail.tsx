"use client";

import type { ReactNode } from "react";

import { AlertIcon, ChainIcon, OrdersIcon } from "@/components/icons";
import { useHasRole, usePersonName, useShell } from "@/components/shell/context";
import { PageHeader, Scroll } from "@/components/shell/page";
import { StatusIcon } from "@/components/status-icon";
import { ControlledTag, CopyButton, DrugName, EmptyState, LoadError, SkeletonRows, TextLink } from "@/components/ui/bits";
import { Button } from "@/components/ui/button";
import { useDialogFor } from "@/components/ui/overlay";
import { isUnknownId } from "@/lib/api";
import type { Eta, Order } from "@/lib/contract";
import { formatExactTime, formatSeconds, formatTime, shortId } from "@/lib/format";
import { wardName } from "@/lib/hospital";
import { actionsFor, manualReason, STATUS_LABEL } from "@/lib/orders";
import { useDrugName, useEta, useOrder, useValidateOrder } from "@/lib/queries";
import { HandoverDialog, RejectDialog, type Handover } from "./actions";
import { Activity } from "./activity";
import { Progress } from "./progress";

export function OrderDetail({ id }: { id: string }) {
  const { data: order, error, refetch } = useOrder(id);
  const { me } = useShell();
  const parent = me.roles.includes("NURSE") || me.roles.includes("PHARMACIST")
    ? { label: "Orders", href: "/app/orders" }
    : { label: "Custody audit", href: "/app/audit" };

  return (
    <>
      <PageHeader icon={<OrdersIcon />} title={shortId(id)} parent={parent}>
        <CopyButton value={id} label="Copy order ID" />
      </PageHeader>
      <Scroll>
        {order ? (
          <Loaded order={order} />
        ) : isUnknownId(error) ? (
          <EmptyState icon={<OrdersIcon />} title="This order doesn't exist">
            <p>Check that the ID is complete.</p>
            <TextLink href={parent.href} className="mt-3 inline-block">
              Back to {parent.label.toLowerCase()}
            </TextLink>
          </EmptyState>
        ) : error ? (
          <LoadError error={error} retry={() => void refetch()} />
        ) : (
          <SkeletonRows />
        )}
      </Scroll>
    </>
  );
}

function Loaded({ order }: { order: Order }) {
  const drugName = useDrugName()(order.drugCode);
  const person = usePersonName();
  const auditor = useHasRole("AUDITOR");
  const nurse = useHasRole("NURSE");
  const pharmacist = useHasRole("PHARMACIST");
  const { data: eta } = useEta(order, nurse || pharmacist);
  const tripSeconds = order.etaSeconds ?? eta?.etaSeconds;

  return (
    <div className="mx-auto flex max-w-[1080px] gap-12 px-6 py-10 max-lg:flex-col max-lg:gap-10 max-sm:px-4 max-sm:py-6">
      <div className="min-w-0 flex-1 space-y-9">
        <div>
          <div className="flex flex-wrap items-center gap-x-3 gap-y-2">
            <h2 className="text-display tracking-[-0.022em]">
              <DrugName>{drugName}</DrugName>
            </h2>
            {order.controlled && <ControlledTag />}
          </div>
          <p className="mt-1.5 text-body text-fg-3">
            {order.qty} {order.qty === 1 ? "unit" : "units"} for patient {order.patientRef}, going to {wardName(order.ward)}
            {order.room && `, room ${order.room}`}
          </p>
        </div>
        <Progress order={order} />
        <NextStep order={order} drugName={drugName} eta={eta} />
        <Activity order={order} />
      </div>

      <aside aria-label="Properties" className="w-[260px] shrink-0 max-lg:w-full">
        <dl className="grid grid-cols-[96px_1fr] gap-y-3 rounded-xl border border-line p-4">
          <Property label="Status">
            <StatusIcon status={order.status} /> {STATUS_LABEL[order.status]}
          </Property>
          <Property label="Patient">{order.patientRef}</Property>
          <Property label="Quantity">{order.qty}</Property>
          <Property label="Ward">
            {order.ward}
            {order.room && <span className="text-fg-3">room {order.room}</span>}
          </Property>
          <Property label="Robot">{order.robotId ?? eta?.robotId}</Property>
          <Property label="Trip time">{tripSeconds != null && `About ${formatSeconds(tripSeconds)}`}</Property>
          <Property label="Ordered by">{person(order.nurseId)}</Property>
          <Property label="Pharmacist">{order.pharmacistId && person(order.pharmacistId)}</Property>
          <Property label="Placed">
            <time dateTime={order.createdAt} title={formatExactTime(order.createdAt)}>
              {formatTime(order.createdAt)}
            </time>
          </Property>
        </dl>
        {auditor && (
          <TextLink href={`/app/audit/${order.id}`} className="mt-3 flex items-center gap-2 px-4">
            <ChainIcon /> Verify the custody record
          </TextLink>
        )}
      </aside>
    </div>
  );
}

function Property({ label, children }: { label: string; children: ReactNode }) {
  return (
    <>
      <dt className="text-fg-3">{label}</dt>
      <dd className="flex min-w-0 flex-wrap items-center gap-2 text-fg">{children || <span className="text-fg-4">None</span>}</dd>
    </>
  );
}

/** The one thing to do or know right now. */
function NextStep({ order, drugName, eta }: { order: Order; drugName: string; eta: Eta | undefined }) {
  const rejecting = useDialogFor<Order>();
  const handing = useDialogFor<Handover>();
  const about = { order, drugName };
  return (
    <>
      <Step order={order} eta={eta} reject={() => rejecting.show(order)} handOver={handing.show} />
      {rejecting.subject && <RejectDialog key={rejecting.opening} {...rejecting.props} {...about} />}
      {handing.subject && <HandoverDialog key={handing.opening} {...handing.props} {...about} kind={handing.subject} />}
    </>
  );
}

function Step({ order, eta, reject, handOver }: {
  order: Order;
  eta: Eta | undefined;
  reject: () => void;
  handOver: (kind: Handover) => void;
}) {
  const { me } = useShell();
  const validate = useValidateOrder();
  const actions = actionsFor(order, me.roles);

  switch (order.status) {
    case "PLACED":
      return (
        <Notice
          title="Waiting for a pharmacist"
          actions={
            actions.includes("validate") && (
              <>
                <Button onClick={reject}>Reject</Button>
                <Button variant="primary" busy={validate.isPending} onClick={() => validate.mutate(order.id)}>
                  Validate
                </Button>
              </>
            )
          }
        >
          {eta?.robotId ? `${eta.robotId} is free to carry it once it is validated.` : eta?.message}
        </Notice>
      );
    case "VALIDATED":
      return (
        <Notice title="Finding a robot">
          {eta?.robotId ? `${eta.robotId} is free and should take it.` : eta?.message}
        </Notice>
      );
    case "ASSIGNED":
      return (
        <Notice
          title={`${order.robotId} is assigned`}
          actions={
            actions.includes("pickup") && (
              <Button variant="primary" onClick={() => handOver("pickup")}>
                Confirm pickup
              </Button>
            )
          }
        >
          It leaves when the pharmacist confirms the pickup.
        </Notice>
      );
    case "PICKED_UP":
      return actions.includes("deliver") ? (
        <Notice
          title={`${order.robotId} is bringing it to you`}
          actions={
            <Button variant="primary" onClick={() => handOver("deliver")}>
              Confirm delivery
            </Button>
          }
        >
          Confirm the delivery when you have the medication.
        </Notice>
      ) : (
        <Notice title={`${order.robotId} is on the way`}>The nurse confirms when it arrives.</Notice>
      );
    case "MANUAL_DELIVERY":
      return (
        <Notice warning title="Deliver this one by hand">
          {manualReason(order.manualDeliveryReason)}.
        </Notice>
      );
    case "CANCELLED":
      return <Notice title="The pharmacy rejected this order">{order.rejectReason}</Notice>;
    case "DELIVERED":
      return null;
  }
}

function Notice({ title, warning, actions, children }: {
  title: string;
  warning?: boolean;
  actions?: ReactNode;
  children?: ReactNode;
}) {
  return (
    <div className="flex items-center gap-4 rounded-xl border border-line bg-raised px-5 py-4 max-sm:flex-col max-sm:items-stretch">
      {warning && <AlertIcon className="text-orange max-sm:hidden" />}
      <div className="min-w-0 flex-1">
        <p className="font-medium text-fg">{title}</p>
        {children && <p className="mt-0.5 text-fg-3">{children}</p>}
      </div>
      {actions && <div className="flex gap-2 max-sm:[&>button]:flex-1">{actions}</div>}
    </div>
  );
}

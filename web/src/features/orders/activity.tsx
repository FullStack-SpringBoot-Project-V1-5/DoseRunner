"use client";

import { ChainIcon } from "@/components/icons";
import { useHasRole, usePersonName } from "@/components/shell/context";
import { StatusIcon } from "@/components/status-icon";
import type { CustodyLink, LinkType, Order, OrderStatus } from "@/lib/contract";
import { formatExactTime, formatTime } from "@/lib/format";
import { useCustodyChain } from "@/lib/queries";

const LINK_STATUS: Record<LinkType, OrderStatus> = {
  ORDER_PLACED: "PLACED",
  ORDER_VALIDATED: "VALIDATED",
  ROBOT_ASSIGNED: "ASSIGNED",
  PICKUP_CONFIRMED: "PICKED_UP",
  DELIVERY_CONFIRMED: "DELIVERED",
  MISSION_ABORTED: "MANUAL_DELIVERY",
};

type Entry = { key: string; status: OrderStatus; text: string; at: string };

function sentence(status: OrderStatus, who: string | null, robotId: string | null): string {
  switch (status) {
    case "PLACED":
      return `${who} placed the order`;
    case "VALIDATED":
      return `${who} validated it`;
    case "ASSIGNED":
      return `${robotId} was assigned`;
    case "PICKED_UP":
      return who ? `${who} handed it to ${robotId}` : `${robotId} left the pharmacy`;
    case "DELIVERED":
      return `${who} received it${robotId ? ` from ${robotId}` : ""}`;
    case "CANCELLED":
      return `${who} rejected the order`;
    case "MANUAL_DELIVERY":
      return robotId ? `${robotId} stopped its mission` : "Moved to manual delivery";
  }
}

/**
 * Pharmacists and auditors may read the custody ledger, which has every step. Everyone else gets what the order itself
 * records: when it was placed and when it last changed.
 */
export function Activity({ order }: { order: Order }) {
  const person = usePersonName();
  const pharmacist = useHasRole("PHARMACIST");
  const auditor = useHasRole("AUDITOR");
  const { data: chain } = useCustodyChain(order.id, pharmacist || auditor);

  const signed = (link: CustodyLink): Entry => {
    const status = LINK_STATUS[link.type];
    return { key: `link-${link.seq}`, status, text: sentence(status, link.actorId && person(link.actorId), link.robotId), at: link.ts };
  };
  const entries: Entry[] = chain?.map(signed) ?? [
    { key: "placed", status: "PLACED", text: sentence("PLACED", person(order.nurseId), null), at: order.createdAt },
  ];
  // The ledger follows the order by a moment and never records a rejection or a timeout.
  if (order.status !== "PLACED" && entries.at(-1)?.status !== order.status) {
    const actor = { DELIVERED: order.deliveredTo, VALIDATED: order.pharmacistId, CANCELLED: order.pharmacistId };
    const id = order.status in actor ? actor[order.status as keyof typeof actor] : null;
    entries.push({
      key: "latest",
      status: order.status,
      text: sentence(order.status, id && person(id), order.status === "MANUAL_DELIVERY" ? null : order.robotId),
      at: order.updatedAt,
    });
  }

  return (
    <section aria-label="Activity">
      <h2 className="text-body">Activity</h2>
      <ol className="mt-3">
        {entries.map((entry, i) => (
          <li key={entry.key} className="relative flex items-center gap-3 py-1.5">
            {i < entries.length - 1 && <span aria-hidden="true" className="absolute top-[25px] left-[6.5px] h-[14px] w-px bg-line-strong" />}
            <StatusIcon status={entry.status} />
            <span className="text-fg-2">{entry.text}</span>
            <time dateTime={entry.at} title={formatExactTime(entry.at)} className="tabular text-fg-3">
              {formatTime(entry.at)}
            </time>
          </li>
        ))}
      </ol>
      {chain && (
        <p className="mt-3 flex items-center gap-2 text-mini text-fg-3">
          <ChainIcon className="size-3.5" /> {chain.length} signed {chain.length === 1 ? "entry" : "entries"} in the custody record
        </p>
      )}
    </section>
  );
}

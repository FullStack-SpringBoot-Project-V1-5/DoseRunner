"use client";

import { motion } from "motion/react";
import Link from "next/link";
import type { KeyboardEvent, ReactNode } from "react";

import { RobotIcon, WardIcon } from "@/components/icons";
import { StatusIcon } from "@/components/status-icon";
import { Chip, ControlledTag, DrugName } from "@/components/ui/bits";
import { useNow } from "@/components/ui/use-now";
import type { Order } from "@/lib/contract";
import { ago, formatExactTime, shortId } from "@/lib/format";
import { wardName } from "@/lib/hospital";

interface OrderRowProps {
  order: Order;
  drugName: string;
  /** Buttons at the end of the row. */
  children?: ReactNode;
  onKeyDown?: (event: KeyboardEvent) => void;
}

/** One order in a list. It grows in when it arrives and folds away when it leaves. */
export function OrderRow({ order, drugName, children, onKeyDown }: OrderRowProps) {
  const now = useNow();
  return (
    <motion.li
      initial={{ height: 0, opacity: 0 }}
      animate={{ height: "auto", opacity: 1 }}
      exit={{ height: 0, opacity: 0 }}
      className="overflow-hidden"
    >
      <div
        onKeyDown={onKeyDown}
        className="group relative mx-2 flex min-h-11 items-center gap-3 rounded-lg px-3 py-1.5 transition-colors duration-100 focus-within:bg-active hover:bg-hover"
      >
        <StatusIcon status={order.status} />
        <span className="w-[62px] shrink-0 font-mono text-mini text-fg-3 max-sm:hidden">{shortId(order.id)}</span>
        <Link
          data-row
          href={`/app/orders/${order.id}`}
          className="min-w-0 flex-1 outline-none after:absolute after:inset-0 after:rounded-lg focus-visible:after:outline-2 focus-visible:after:-outline-offset-2 focus-visible:after:outline-accent"
        >
          <span className="mr-2 font-medium text-fg">
            <DrugName>{drugName}</DrugName>
          </span>
          <span className="tabular whitespace-nowrap text-fg-3">× {order.qty}</span>
        </Link>
        {order.controlled && <ControlledTag compact />}
        {order.robotId && !children && (
          <Chip className="max-md:hidden">
            <RobotIcon /> {order.robotId}
          </Chip>
        )}
        <Chip title={wardName(order.ward)}>
          <WardIcon className="max-sm:hidden" /> {order.ward}
        </Chip>
        <time
          dateTime={order.createdAt}
          title={formatExactTime(order.createdAt)}
          className="tabular w-8 shrink-0 text-right text-mini text-fg-3"
        >
          {ago(order.createdAt, now)}
        </time>
        {children && <div className="relative flex items-center gap-1.5">{children}</div>}
      </div>
    </motion.li>
  );
}

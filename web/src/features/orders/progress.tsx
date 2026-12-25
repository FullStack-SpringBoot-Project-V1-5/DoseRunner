"use client";

import { clsx } from "clsx";
import { motion } from "motion/react";

import { StatusIcon } from "@/components/status-icon";
import type { Order } from "@/lib/contract";
import { DELIVERY_STEPS, STATUS_LABEL } from "@/lib/orders";

/** The order's route from ward request to bedside, drawn as a line it travels along. */
export function Progress({ order }: { order: Order }) {
  const reached = DELIVERY_STEPS.findIndex((step) => step === order.status);
  if (reached === -1) return null;
  const share = reached / (DELIVERY_STEPS.length - 1);

  return (
    <ol aria-label="Progress" className="relative grid grid-cols-5">
      <span aria-hidden="true" className="absolute top-[11px] right-[10%] left-[10%] h-px bg-line-strong">
        <motion.span
          className="block h-full origin-left bg-accent"
          initial={{ scaleX: 0 }}
          animate={{ scaleX: share }}
          transition={{ duration: 0.7, ease: [0.19, 1, 0.22, 1] }}
        />
      </span>
      {DELIVERY_STEPS.map((step, i) => {
        const current = i === reached;
        const moving = current && step !== "DELIVERED";
        return (
          <li key={step} aria-current={current ? "step" : undefined} className="flex flex-col items-center gap-2 text-center">
            <span className="relative grid size-[22px] place-items-center bg-panel">
              {moving && <span className="absolute size-3 animate-ping-soft rounded-full bg-fg-3 motion-reduce:hidden" />}
              {i <= reached ? (
                <StatusIcon status={i < reached ? "DELIVERED" : step} size={16} />
              ) : (
                <span className="size-2 rounded-full bg-fg-4" />
              )}
            </span>
            <span className={clsx("text-mini", current ? "font-medium text-fg" : "text-fg-3")}>{STATUS_LABEL[step]}</span>
          </li>
        );
      })}
    </ol>
  );
}

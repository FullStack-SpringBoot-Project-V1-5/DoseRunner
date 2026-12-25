import type { OrderStatus } from "@/lib/contract";
import { STATUS_LABEL } from "@/lib/orders";

type Look = { color: string; progress: number } | { color: string; mark: string };

const LOOKS: Record<OrderStatus, Look> = {
  PLACED: { color: "var(--color-fg-2)", progress: 0 },
  VALIDATED: { color: "var(--color-yellow)", progress: 0.25 },
  ASSIGNED: { color: "var(--color-yellow)", progress: 0.5 },
  PICKED_UP: { color: "var(--color-green)", progress: 0.75 },
  DELIVERED: { color: "var(--color-accent)", mark: "m4.6 7.2 1.7 1.7 3.2-3.6" },
  CANCELLED: { color: "var(--color-fg-3)", mark: "m5.2 5.2 3.6 3.6M8.8 5.2 5.2 8.8" },
  MANUAL_DELIVERY: { color: "var(--color-orange)", mark: "M7 4.3v3.2M7 9.7h.01" },
};

const PIE = 2 * Math.PI * 2;

/** A ring that fills as the order moves, so a column of them reads at a glance. */
export function StatusIcon({ status, size = 14 }: { status: OrderStatus; size?: number }) {
  const look = LOOKS[status];
  return (
    <svg width={size} height={size} viewBox="0 0 14 14" role="img" aria-label={STATUS_LABEL[status]} className="shrink-0">
      {"mark" in look ? (
        <>
          <circle cx="7" cy="7" r="6.5" fill={look.color} />
          <path d={look.mark} fill="none" stroke="var(--color-panel)" strokeWidth="1.5" strokeLinecap="round" strokeLinejoin="round" />
        </>
      ) : (
        <>
          <circle cx="7" cy="7" r="5.75" fill="none" stroke={look.color} strokeWidth="1.5" />
          <circle
            cx="7"
            cy="7"
            r="2"
            fill="none"
            stroke={look.color}
            strokeWidth="4"
            strokeDasharray={PIE}
            strokeDashoffset={PIE * (1 - look.progress)}
            transform="rotate(-90 7 7)"
            className="transition-[stroke-dashoffset] duration-500 ease-out-expo"
          />
        </>
      )}
    </svg>
  );
}

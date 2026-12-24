import type { Drug, Order, OrderStatus, PlaceOrder, Role } from "./contract";

/** Limits enforced by order-service's OrderBO. */
export const MAX_QTY = 100;
export const MAX_CONTROLLED_QTY = 10;

export const STATUS_LABEL: Record<OrderStatus, string> = {
  PLACED: "Placed",
  VALIDATED: "Validated",
  ASSIGNED: "Robot assigned",
  PICKED_UP: "In transit",
  DELIVERED: "Delivered",
  CANCELLED: "Rejected",
  MANUAL_DELIVERY: "Manual delivery",
};

/** The happy path, in order. The other two statuses leave it. */
export const DELIVERY_STEPS = ["PLACED", "VALIDATED", "ASSIGNED", "PICKED_UP", "DELIVERED"] as const satisfies readonly OrderStatus[];

export type OrderAction = "validate" | "reject" | "pickup" | "deliver";

/** Who may do what, and from which status. Mirrors the @PreAuthorize rules and OrderStatus.allowedNext(). */
const ACTIONS: Record<OrderAction, { from: OrderStatus; role: Role }> = {
  validate: { from: "PLACED", role: "PHARMACIST" },
  reject: { from: "PLACED", role: "PHARMACIST" },
  pickup: { from: "ASSIGNED", role: "PHARMACIST" },
  deliver: { from: "PICKED_UP", role: "NURSE" },
};

export function actionsFor(order: Pick<Order, "status">, roles: readonly Role[]): OrderAction[] {
  return (Object.keys(ACTIONS) as OrderAction[]).filter(
    (action) => ACTIONS[action].from === order.status && roles.includes(ACTIONS[action].role),
  );
}

export function isSettled(status: OrderStatus): boolean {
  return status === "DELIVERED" || status === "CANCELLED" || status === "MANUAL_DELIVERY";
}

export function maxQty(drug: Pick<Drug, "controlled"> | undefined): number {
  return drug?.controlled ? MAX_CONTROLLED_QTY : MAX_QTY;
}

export type OrderDraft = { patientRef: string; drug: Drug | undefined; qty: number; ward: string; room: string };

/** The request for a draft, or the first thing still missing from it. */
export function toRequest(draft: OrderDraft): { request: PlaceOrder } | { problem: string } {
  const patientRef = draft.patientRef.trim();
  const room = draft.room.trim();
  if (!draft.drug) return { problem: "Choose a medication" };
  if (!patientRef) return { problem: "Add a patient reference" };
  if (!draft.ward) return { problem: "Choose a ward" };
  const limit = maxQty(draft.drug);
  if (!Number.isInteger(draft.qty) || draft.qty < 1 || draft.qty > limit) {
    return { problem: draft.drug.controlled ? `Controlled drugs are limited to ${limit} per order` : `Quantity must be 1 to ${limit}` };
  }
  return { request: { patientRef, drugCode: draft.drug.code, qty: draft.qty, ward: draft.ward, ...(room && { room }) } };
}

/** DISPATCH_TIMEOUT and MISSION_ABORTED_<reason> come from order-service's SagaBO. */
export function manualReason(reason: string | null): string {
  if (reason === "DISPATCH_TIMEOUT") return "No robot was free in time";
  if (reason?.startsWith("MISSION_ABORTED_")) {
    return `Robot mission stopped: ${reason.slice("MISSION_ABORTED_".length).toLowerCase().replaceAll("_", " ")}`;
  }
  return "Needs a person to deliver it";
}

/**
 * The order ID in a pasted text, or null. In lower case, because custody-service compares IDs letter by letter. Custody
 * records can carry other IDs, such as the seeded ORD-DEMO-1, which no order matches.
 */
export function parseOrderId(text: string): string | null {
  const id = text.trim().toLowerCase();
  return /^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/.test(id) ? id : null;
}

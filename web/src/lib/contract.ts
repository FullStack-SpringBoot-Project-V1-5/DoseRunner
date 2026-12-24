/** The REST contract of the DoseRunner services. tests/contract.test.ts compares it with the Java records. */

export const ROLES = ["NURSE", "PHARMACIST", "OPERATOR", "AUDITOR", "ADMIN"] as const;
export type Role = (typeof ROLES)[number];

export const ORDER_STATUSES = [
  "PLACED",
  "VALIDATED",
  "ASSIGNED",
  "PICKED_UP",
  "DELIVERED",
  "CANCELLED",
  "MANUAL_DELIVERY",
] as const;
export type OrderStatus = (typeof ORDER_STATUSES)[number];

export const LINK_TYPES = [
  "ORDER_PLACED",
  "ORDER_VALIDATED",
  "ROBOT_ASSIGNED",
  "PICKUP_CONFIRMED",
  "DELIVERY_CONFIRMED",
  "MISSION_ABORTED",
] as const;
export type LinkType = (typeof LINK_TYPES)[number];

export interface Me {
  id: string;
  username: string;
  roles: Role[];
}

export interface User extends Me {
  enabled: boolean;
}

export interface Token {
  accessToken: string;
  tokenType: string;
  expiresIn: number;
}

export interface Order {
  id: string;
  patientRef: string;
  drugCode: string;
  qty: number;
  controlled: boolean;
  ward: string;
  room: string | null;
  status: OrderStatus;
  nurseId: string;
  pharmacistId: string | null;
  rejectReason: string | null;
  robotId: string | null;
  etaSeconds: number | null;
  deliveredTo: string | null;
  manualDeliveryReason: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface PlaceOrder {
  patientRef: string;
  drugCode: string;
  qty: number;
  ward: string;
  room?: string;
}

export interface Eta {
  orderId: string;
  status: OrderStatus;
  source: "ASSIGNED_ROBOT" | "DISPATCH_ESTIMATE" | "UNAVAILABLE" | "NOT_APPLICABLE";
  etaSeconds: number | null;
  robotId: string | null;
  message: string;
}

export interface Page<T> {
  content: T[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

export interface Drug {
  code: string;
  name: string;
  form: string;
  controlled: boolean;
}

export interface Stock {
  drugCode: string;
  available: number;
  reserved: number;
}

export interface Robot {
  id: string;
  x: number;
  y: number;
  battery: number;
  status: "IDLE" | "BUSY" | "OFFLINE";
}

export interface Mission {
  id: string;
  orderId: string;
  robotId: string;
  status: "ASSIGNED" | "COMPLETED" | "ABORTED";
}

export interface DeadLetters {
  status: string;
  count: number | null;
  checkedAt: string | null;
}

export interface CustodyLink {
  seq: number;
  type: LinkType;
  eventId: string;
  actorId: string | null;
  robotId: string | null;
  ts: string;
  payloadHash: string;
  prevHash: string;
  signature: string;
}

export interface Verification {
  orderId: string;
  valid: boolean;
  links: number;
  brokenAtSeq?: number;
  reason?: string;
}

export interface PublicKey {
  algorithm: string;
  publicKey: string;
}

export interface ApiErrorBody {
  timestamp: string;
  status: number;
  error: string;
  message: string;
  path: string;
  traceId: string | null;
  fieldErrors: { field: string; message: string }[];
}

import type { Metadata } from "next";

import { OrderList } from "@/features/orders/order-list";
import { requireRole } from "@/lib/session";

export const metadata: Metadata = { title: "Orders" };

export default async function Page() {
  await requireRole(["NURSE", "PHARMACIST"]);
  return <OrderList />;
}

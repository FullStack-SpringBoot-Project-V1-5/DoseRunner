import type { Metadata } from "next";

import { OrderDetail } from "@/features/orders/order-detail";
import { ORDER_READERS } from "@/lib/access";
import { shortId } from "@/lib/format";
import { requireRole } from "@/lib/session";

export async function generateMetadata({ params }: PageProps<"/app/orders/[id]">): Promise<Metadata> {
  return { title: `Order ${shortId((await params).id)}` };
}

export default async function Page({ params }: PageProps<"/app/orders/[id]">) {
  await requireRole(ORDER_READERS);
  return <OrderDetail id={(await params).id} />;
}

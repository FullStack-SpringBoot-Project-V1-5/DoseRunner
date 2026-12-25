import type { Metadata } from "next";

import { PharmacyQueue } from "@/features/pharmacy/queue";
import { requireRole } from "@/lib/session";

export const metadata: Metadata = { title: "Pharmacy queue" };

export default async function Page() {
  await requireRole(["PHARMACIST"]);
  return <PharmacyQueue />;
}

import type { Metadata } from "next";

import { Fleet } from "@/features/fleet/fleet";
import { requireRole } from "@/lib/session";

export const metadata: Metadata = { title: "Fleet" };

export default async function Page() {
  await requireRole(["OPERATOR", "PHARMACIST"]);
  return <Fleet />;
}

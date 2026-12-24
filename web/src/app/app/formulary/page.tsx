import type { Metadata } from "next";

import { Formulary } from "@/features/formulary/formulary";
import { requireRole } from "@/lib/session";

export const metadata: Metadata = { title: "Formulary" };

export default async function Page() {
  await requireRole(["PHARMACIST"]);
  return <Formulary />;
}

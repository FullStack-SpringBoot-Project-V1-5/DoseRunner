import type { Metadata } from "next";

import { AuditSearch } from "@/features/audit/search";
import { requireRole } from "@/lib/session";

export const metadata: Metadata = { title: "Custody audit" };

export default async function Page() {
  await requireRole(["AUDITOR"]);
  return <AuditSearch />;
}

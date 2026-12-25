import type { Metadata } from "next";

import { Members } from "@/features/members/members";
import { requireRole } from "@/lib/session";

export const metadata: Metadata = { title: "Members" };

export default async function Page() {
  await requireRole(["ADMIN"]);
  return <Members />;
}

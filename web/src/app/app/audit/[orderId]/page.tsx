import type { Metadata } from "next";

import { AuditRecord } from "@/features/audit/record";
import { shortId } from "@/lib/format";
import { requireRole } from "@/lib/session";

export async function generateMetadata({ params }: PageProps<"/app/audit/[orderId]">): Promise<Metadata> {
  return { title: `Custody of ${shortId(decodeURIComponent((await params).orderId))}` };
}

export default async function Page({ params }: PageProps<"/app/audit/[orderId]">) {
  await requireRole(["AUDITOR"]);
  return <AuditRecord orderId={decodeURIComponent((await params).orderId)} />;
}

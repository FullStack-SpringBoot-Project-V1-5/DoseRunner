import type { Metadata } from "next";
import { redirect } from "next/navigation";

import { NoAccess } from "@/components/shell/no-access";
import { sectionsFor } from "@/lib/access";
import { getMe } from "@/lib/session";

export const metadata: Metadata = { title: "No access yet" };

export default async function Page() {
  const me = await getMe();
  if (!me || sectionsFor(me.roles).length > 0) redirect("/");
  return <NoAccess />;
}

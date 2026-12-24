import { redirect } from "next/navigation";

import { homeFor } from "@/lib/access";
import { getMe } from "@/lib/session";

export default async function Home() {
  const me = await getMe();
  redirect(me ? homeFor(me.roles) : "/login");
}

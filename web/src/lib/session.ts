import "server-only";

import { cookies } from "next/headers";
import { redirect } from "next/navigation";
import { cache } from "react";

import { homeFor } from "./access";
import { backendUrl } from "./backend";
import type { Me, Role } from "./contract";

/** Same name as identity-service's own cookie, so one login also opens the services' Thymeleaf pages. */
export const TOKEN_COOKIE = "DR_TOKEN";

/** Who is logged in, as identity-service sees it; null when the token is missing or no longer accepted. */
export const getMe = cache(async (): Promise<Me | null> => {
  const token = (await cookies()).get(TOKEN_COOKIE)?.value;
  if (!token) return null;
  const response = await fetch(backendUrl(["auth", "me"])!, {
    headers: { Authorization: `Bearer ${token}` },
    cache: "no-store",
    signal: AbortSignal.timeout(8_000),
  });
  if (response.status === 401 || response.status === 404) return null;
  if (!response.ok) throw new Error(`identity-service answered ${response.status}`);
  return (await response.json()) as Me;
});

/** For pages: sends people who may not open this one to a page they can. The services check every call again. */
export async function requireRole(allowed: readonly Role[]): Promise<Me> {
  const me = await getMe();
  if (!me) redirect("/login");
  if (!me.roles.some((role) => allowed.includes(role))) redirect(homeFor(me.roles));
  return me;
}

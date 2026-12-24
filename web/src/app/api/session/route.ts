import { cookies } from "next/headers";
import type { NextRequest } from "next/server";

import { homeFor } from "@/lib/access";
import { backendUrl } from "@/lib/backend";
import type { ApiErrorBody, Me, Token } from "@/lib/contract";
import { apiError, failureReason, isCrossSite } from "@/lib/http";
import { TOKEN_COOKIE } from "@/lib/session";

const PATH = "/api/session";

/** Log in: trades a username and password for the HttpOnly token cookie. */
export async function POST(request: NextRequest): Promise<Response> {
  if (isCrossSite(request)) return apiError(403, "Forbidden", "Cross-site request refused", PATH);
  try {
    const login = await fetch(backendUrl(["auth", "login"])!, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: await request.text(),
      cache: "no-store",
      signal: AbortSignal.timeout(12_000),
    });
    if (!login.ok) {
      const problem = (await login.json().catch(() => null)) as ApiErrorBody | null;
      return apiError(login.status, login.statusText, problem?.message ?? "Login failed", PATH);
    }
    const token = (await login.json()) as Token;

    const who = await fetch(backendUrl(["auth", "me"])!, {
      headers: { Authorization: `Bearer ${token.accessToken}` },
      cache: "no-store",
      signal: AbortSignal.timeout(12_000),
    });
    if (!who.ok) throw new Error(`/auth/me answered ${who.status} for a fresh token`);
    const me = (await who.json()) as Me;

    const secure = (request.headers.get("x-forwarded-proto") ?? request.nextUrl.protocol).startsWith("https");
    (await cookies()).set(TOKEN_COOKIE, token.accessToken, {
      httpOnly: true,
      sameSite: "lax",
      secure,
      path: "/",
      maxAge: token.expiresIn,
    });
    return Response.json({ me, home: homeFor(me.roles) });
  } catch (error) {
    console.error(`Login could not reach identity-service: ${failureReason(error)}`);
    return apiError(503, "Service Unavailable", "Can't reach the login service. Try again in a moment.", PATH);
  }
}

/** Log out. The JWT itself stays valid until it expires (15 minutes): identity-service keeps no session to end. */
export async function DELETE(request: NextRequest): Promise<Response> {
  if (isCrossSite(request)) return apiError(403, "Forbidden", "Cross-site request refused", PATH);
  (await cookies()).delete(TOKEN_COOKIE);
  return new Response(null, { status: 204 });
}

import type { NextRequest } from "next/server";

import { backendUrl } from "@/lib/backend";
import { apiError, failureReason, isCrossSite } from "@/lib/http";
import { TOKEN_COOKIE } from "@/lib/session";

const RESPONSE_HEADERS = ["content-type", "x-request-id", "retry-after"];

/**
 * Forwards an API call to the service that owns it, turning the HttpOnly cookie into the Bearer token the services
 * expect. The token never reaches the page's JavaScript.
 */
async function forward(request: NextRequest, context: RouteContext<"/api/[...path]">): Promise<Response> {
  const { path } = await context.params;
  const url = path.join("/") === "auth/login" ? null : backendUrl(path, request.nextUrl.search);
  if (!url) return apiError(404, "Not Found", "No such endpoint", request.nextUrl.pathname);

  const writes = request.method !== "GET";
  if (writes && isCrossSite(request)) {
    return apiError(403, "Forbidden", "Cross-site request refused", url.pathname);
  }

  const token = request.cookies.get(TOKEN_COOKIE)?.value;
  if (!token) return apiError(401, "Unauthorized", "Your session has ended", url.pathname);

  const headers = new Headers({ Authorization: `Bearer ${token}`, Accept: "application/json" });
  const body = writes ? await request.text() : undefined;
  if (body) headers.set("Content-Type", "application/json");

  try {
    const response = await fetch(url, {
      method: request.method,
      headers,
      body: body || undefined,
      cache: "no-store",
      signal: AbortSignal.timeout(12_000),
    });
    const kept = new Headers({ "Cache-Control": "no-store" });
    for (const name of RESPONSE_HEADERS) {
      const value = response.headers.get(name);
      if (value) kept.set(name, value);
    }
    return new Response(response.body, { status: response.status, headers: kept });
  } catch (error) {
    console.error(`${request.method} ${url.origin}${url.pathname} failed: ${failureReason(error)}`);
    return apiError(503, "Service Unavailable", "This service is not responding. Try again in a moment.", url.pathname);
  }
}

export { forward as GET, forward as PATCH, forward as POST, forward as PUT };

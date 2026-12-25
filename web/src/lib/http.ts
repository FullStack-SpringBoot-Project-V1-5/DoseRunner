import type { ApiErrorBody } from "./contract";

/** An error in the services' own ApiError shape, for failures that happen before any service is reached. */
export function apiError(status: number, error: string, message: string, path: string): Response {
  const body: ApiErrorBody = {
    timestamp: new Date().toISOString(),
    status,
    error,
    message,
    path,
    traceId: null,
    fieldErrors: [],
  };
  return Response.json(body, { status, headers: { "Cache-Control": "no-store" } });
}

/** Browsers send Sec-Fetch-Site on every request; a write from another site is refused. */
export function isCrossSite(request: Request): boolean {
  const site = request.headers.get("sec-fetch-site");
  return site !== null && site !== "same-origin" && site !== "none";
}

/** Why a call to a service failed, in one line: in an outage every open page fails every few seconds. */
export function failureReason(error: unknown): string {
  if (!(error instanceof Error)) return String(error);
  const cause = error.cause as NodeJS.ErrnoException | undefined;
  // "localhost" is tried over IPv6 and IPv4, and that failure has a code but an empty message.
  return cause?.message || cause?.code || error.message;
}

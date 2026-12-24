import type { ApiErrorBody } from "./contract";
import { endSession } from "./session-state";

export class ApiError extends Error {
  readonly status: number;
  readonly traceId: string | null;

  constructor(body: Pick<ApiErrorBody, "status" | "message" | "traceId"> & Partial<ApiErrorBody>) {
    const fields = body.fieldErrors?.map((f) => `${f.field} ${f.message}`).join(", ");
    super(fields || body.message);
    this.name = "ApiError";
    this.status = body.status;
    this.traceId = body.traceId;
  }
}

export function isConflict(error: unknown): boolean {
  return error instanceof ApiError && error.status === 409;
}

/** No clear answer came back, so a write may have happened all the same. */
export function isUnanswered(error: unknown): boolean {
  return error instanceof ApiError && (error.status === 0 || error.status >= 500);
}

/** Nothing has this ID. A 400 to a plain read means that it does not even look like one. */
export function isUnknownId(error: unknown): boolean {
  return error instanceof ApiError && (error.status === 404 || error.status === 400);
}

async function call<T>(method: string, path: string, body?: unknown): Promise<T> {
  let response: Response;
  try {
    response = await fetch(`/api${path}`, {
      method,
      headers: body === undefined ? undefined : { "Content-Type": "application/json" },
      body: body === undefined ? undefined : JSON.stringify(body),
    });
  } catch {
    throw new ApiError({ status: 0, message: "You appear to be offline", traceId: null });
  }
  if (response.ok) return (response.status === 204 ? undefined : await response.json()) as T;

  const problem = (await response.json().catch(() => null)) as ApiErrorBody | null;
  if (response.status === 401 && path !== "/session") endSession();
  throw new ApiError(problem ?? { status: response.status, message: "Something went wrong", traceId: null });
}

export const api = {
  get: <T>(path: string) => call<T>("GET", path),
  post: <T>(path: string, body?: unknown) => call<T>("POST", path, body),
  put: <T>(path: string, body: unknown) => call<T>("PUT", path, body),
  patch: <T>(path: string, body: unknown) => call<T>("PATCH", path, body),
  delete: (path: string) => call<void>("DELETE", path),
};

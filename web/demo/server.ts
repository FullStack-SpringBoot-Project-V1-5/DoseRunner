/** The Istio gateway and the services behind it, in one small process. For demos and tests only. */
import { randomUUID } from "node:crypto";
import { createServer, type Server } from "node:http";

import type { ApiErrorBody, Role } from "../src/lib/contract.ts";
import { Hospital, orderView, Refusal, robotView, userView } from "./hospital.ts";

const TOKEN_SECONDS = 900;

type Json = Record<string, unknown>;
interface Call {
  params: Record<string, string>;
  query: URLSearchParams;
  body: Json;
  user: { id: string; roles: Role[] };
}
type Route = [method: string, pattern: RegExp, roles: readonly Role[], handle: (call: Call) => unknown, status?: number];

const ANYONE: readonly Role[] = ["NURSE", "PHARMACIST", "OPERATOR", "AUDITOR", "ADMIN"];

function text(body: Json, field: string, max: number): string {
  const value = body[field];
  if (typeof value !== "string" || !value.trim()) throw new FieldProblem(field, "must not be blank");
  if (value.length > max) throw new FieldProblem(field, `size must be between 0 and ${max}`);
  return value;
}

class FieldProblem extends Error {
  readonly field: string;
  constructor(field: string, message: string) {
    super(message);
    this.field = field;
  }
}

function routes(h: Hospital): Route[] {
  const id = "(?<id>[^/]+)";
  const at = (path: string) => new RegExp(`^${path}$`);
  return [
    ["GET", at("/auth/me"), ANYONE, ({ user }) => {
      const { id: userId, username, roles } = h.accounts.find((a) => a.id === user.id)!;
      return { id: userId, username, roles };
    }],
    ["GET", at("/admin/users"), ["ADMIN"], () =>
      h.accounts.map(userView).sort((a, b) => a.username.localeCompare(b.username))],
    ["POST", at("/admin/users"), ["ADMIN"], ({ body }) =>
      userView(h.createUser(text(body, "username", 64), text(body, "password", 72), body.roles as string[])), 201],
    ["PUT", at(`/admin/users/${id}/roles`), ["ADMIN"], ({ params, body }) =>
      userView(h.updateUser(params.id!, { roles: body.roles as string[] }))],
    ["PATCH", at(`/admin/users/${id}`), ["ADMIN"], ({ params, body }) =>
      userView(h.updateUser(params.id!, { enabled: body.enabled as boolean }))],

    ["POST", at("/orders"), ["NURSE"], ({ body, user }) =>
      orderView(h.place({
        patientRef: text(body, "patientRef", 64),
        drugCode: text(body, "drugCode", 32),
        qty: Number(body.qty),
        ward: text(body, "ward", 32),
        room: body.room === undefined ? undefined : text(body, "room", 16),
      }, user, Date.now())), 201],
    ["GET", at("/orders"), ["NURSE", "PHARMACIST"], ({ query }) =>
      h.search(query.get("status"), query.get("ward"), Number(query.get("page") ?? 0), Number(query.get("size") ?? 20))],
    ["GET", at(`/orders/${id}`), ["NURSE", "PHARMACIST", "AUDITOR"], ({ params }) => orderView(h.find(params.id!))],
    ["GET", at(`/orders/${id}/eta`), ["NURSE", "PHARMACIST"], ({ params }) => h.eta(params.id!)],
    ["POST", at(`/orders/${id}/delivery`), ["NURSE"], ({ params, body, user }) =>
      orderView(h.confirmDelivery(params.id!, text(body, "robotId", 64), user, Date.now()))],

    ["GET", at("/pharmacy/queue"), ["PHARMACIST"], () => h.queue()],
    ["GET", at("/pharmacy/stock"), ["PHARMACIST"], () => [...h.stock.values()]],
    ["POST", at(`/pharmacy/orders/${id}/validate`), ["PHARMACIST"], ({ params, user }) =>
      orderView(h.validate(params.id!, user, Date.now()))],
    ["POST", at(`/pharmacy/orders/${id}/reject`), ["PHARMACIST"], ({ params, body, user }) =>
      orderView(h.reject(params.id!, user, text(body, "reason", 512), Date.now()))],
    ["POST", at(`/pharmacy/orders/${id}/pickup`), ["PHARMACIST"], ({ params, body, user }) =>
      orderView(h.confirmPickup(params.id!, text(body, "robotId", 64), user, Date.now()))],
    ["GET", at("/formulary"), ANYONE, () => [...h.drugs.values()]],
    ["PUT", at(`/formulary/${id}`), ["PHARMACIST"], ({ params, body }) =>
      h.updateDrug(params.id!, { name: text(body, "name", 128), form: text(body, "form", 32), controlled: Boolean(body.controlled) })],

    ["GET", at("/fleet/robots"), ["OPERATOR", "PHARMACIST"], () => h.robots.map(robotView)],
    ["GET", at("/fleet/missions"), ["OPERATOR"], () => h.missions.filter((m) => m.status === "ASSIGNED")],
    ["GET", at("/fleet/dlq"), ["OPERATOR"], () => ({ status: "Available", count: 0, checkedAt: new Date().toISOString() })],

    ["GET", at(`/custody/orders/${id}`), ["AUDITOR", "PHARMACIST"], ({ params }) => h.chain(params.id!)],
    ["GET", at(`/custody/orders/${id}/verify`), ["AUDITOR"], ({ params }) => h.verify(params.id!)],
    ["GET", at("/custody/public-key"), ["AUDITOR"], () => ({ algorithm: "Ed25519", publicKey: h.publicKey() })],
  ];
}

export function createDemoServer(options: { traffic: boolean }): { server: Server; hospital: Hospital } {
  const hospital = new Hospital(Date.now(), options);
  const table = routes(hospital);
  const tokens = new Map<string, { userId: string; roles: Role[]; expires: number }>();
  const clock = setInterval(() => hospital.tick(Date.now()), 1_000);

  const server = createServer(async (request, response) => {
    const url = new URL(request.url!, "http://demo");
    const traceId = randomUUID().replaceAll("-", "");
    const send = (status: number, body: unknown) => {
      response.writeHead(status, { "Content-Type": "application/json", "x-request-id": traceId });
      response.end(JSON.stringify(body));
    };
    const fail = (status: number, message: string, fieldErrors: ApiErrorBody["fieldErrors"] = []) =>
      send(status, {
        timestamp: new Date().toISOString(),
        status,
        error: { 400: "Bad Request", 401: "Unauthorized", 403: "Forbidden", 404: "Not Found", 409: "Conflict" }[status] ?? "Error",
        message,
        path: url.pathname,
        traceId,
        fieldErrors,
      } satisfies ApiErrorBody);

    try {
      let raw = "";
      for await (const chunk of request) raw += chunk;
      const body = (raw ? JSON.parse(raw) : {}) as Json;

      if (request.method === "POST" && url.pathname === "/auth/login") {
        const account = hospital.login(text(body, "username", 64), text(body, "password", 72));
        const accessToken = randomUUID();
        tokens.set(accessToken, { userId: account.id, roles: account.roles, expires: Date.now() + TOKEN_SECONDS * 1000 });
        return send(200, { accessToken, tokenType: "Bearer", expiresIn: TOKEN_SECONDS });
      }

      const token = tokens.get(request.headers.authorization?.replace("Bearer ", "") ?? "");
      if (!token || token.expires < Date.now()) return fail(401, "Authentication is required");

      for (const [method, pattern, roles, handle, status = 200] of table) {
        const match = method === request.method ? pattern.exec(url.pathname) : null;
        if (!match) continue;
        if (!roles.some((role) => token.roles.includes(role))) return fail(403, "Access is denied");
        const params = Object.fromEntries(Object.entries(match.groups ?? {}).map(([k, v]) => [k, decodeURIComponent(v)]));
        return send(status, handle({ params, query: url.searchParams, body, user: { id: token.userId, roles: token.roles } }));
      }
      fail(404, `No static resource ${url.pathname.slice(1)}`);
    } catch (error) {
      if (error instanceof Refusal) return fail(error.status, error.message);
      if (error instanceof FieldProblem) {
        return fail(400, "Validation failed", [{ field: error.field, message: error.message }]);
      }
      console.error(error);
      fail(500, "Unexpected error");
    }
  });
  server.on("close", () => clearInterval(clock));
  return { server, hospital };
}

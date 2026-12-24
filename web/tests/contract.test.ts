/**
 * Compares the frontend with the Java sources it talks to: a renamed field, a new status or a moved ward fails here
 * instead of showing up as a blank on someone's screen.
 */
import { afterAll, beforeAll, describe, expect, it } from "vitest";

import { FORMULARY } from "../demo/formulary.ts";
import { LINK_TYPES, ORDER_STATUSES, ROLES, type Order } from "@/lib/contract";
import { FLOOR_HEIGHT, FLOOR_WIDTH, isWall, PHARMACY, WARDS } from "@/lib/hospital";
import { MAX_CONTROLLED_QTY, MAX_QTY } from "@/lib/orders";
import { enumConstants, readRepo, recordFields, startDemo } from "./support";

describe("enums and limits", () => {
  it("knows every role, order status and custody link type", () => {
    expect([...ROLES]).toEqual(enumConstants("identity-service", "identity/dao/Role"));
    expect([...ORDER_STATUSES].sort()).toEqual(enumConstants("order-service", "order/shared/OrderStatus").sort());
    expect([...LINK_TYPES]).toEqual(enumConstants("custody-service", "custody/bo/LinkType"));
  });

  it("uses order-service's quantity limits", () => {
    const rules = readRepo("order-service/src/main/java/tn/rnu/eniso/doserunner/order/bo/OrderBO.java");
    expect(rules).toContain(`MAX_QTY = ${MAX_QTY};`);
    expect(rules).toContain(`MAX_CONTROLLED_QTY = ${MAX_CONTROLLED_QTY};`);
  });
});

describe("hospital floor", () => {
  const seed = readRepo("order-service/src/main/resources/db/migration/V2__seed_formulary.sql");

  it("has the seeded wards at the seeded cells", () => {
    const rows = [...seed.matchAll(/\('([\w-]+)',\s*'([^']+)',\s*(\d+),\s*(\d+), (TRUE|FALSE)\)/g)];
    const wards = rows.map(([, code, name, x, y]) => ({ code, name, x: Number(x), y: Number(y) }));
    expect([PHARMACY, ...WARDS]).toEqual(wards);
  });

  it("has dispatch-service's walls", () => {
    const rows = readRepo("dispatch-service/src/main/resources/routing/floor.txt").trimEnd().split("\n");
    const drawn = Array.from({ length: FLOOR_HEIGHT }, (_, y) =>
      Array.from({ length: FLOOR_WIDTH }, (_, x) => (isWall({ x, y }) ? "#" : ".")).join(""),
    );
    expect(drawn).toEqual(rows);
  });

  it("demo formulary matches the seeded drugs and stock", () => {
    const drugs = [...seed.matchAll(/\('([\w-]+)',\s*'([^']+)',\s*'(\w+)',\s*(TRUE|FALSE)\)/g)];
    const stock = new Map([...seed.matchAll(/\('([\w-]+)',\s+(\d+), 0\)/g)].map(([, code, n]) => [code, Number(n)]));
    expect(FORMULARY).toEqual(drugs.map(([, code, name, form, c]) => [code, name, form, c === "TRUE", stock.get(code!)]));
  });
});

describe("response shapes (demo gateway against the Java records)", () => {
  let demo: Awaited<ReturnType<typeof startDemo>>;
  beforeAll(async () => {
    demo = await startDemo({ traffic: true });
  });
  afterAll(() => demo.stop());

  const keysOf = (value: unknown) => Object.keys(value as object).sort();
  const first = (value: unknown) => (value as unknown[])[0];

  it.each([
    ["operator", "/auth/me", recordFields("identity-service", "identity/facade/dto/MeView"), (b: unknown) => b],
    ["admin", "/admin/users", recordFields("identity-service", "identity/facade/dto/UserView"), first],
    ["nurse", "/orders", recordFields("order-service", "order/facade/PageView"), (b: unknown) => b],
    ["nurse", "/orders", recordFields("order-service", "order/facade/OrderView"), (b: unknown) => first((b as { content: unknown }).content)],
    ["pharmacist", "/pharmacy/queue", recordFields("order-service", "order/facade/OrderView"), first],
    ["pharmacist", "/pharmacy/stock", recordFields("order-service", "order/facade/StockView"), first],
    ["nurse", "/formulary", recordFields("order-service", "order/facade/DrugView"), first],
    ["operator", "/fleet/robots", recordFields("dispatch-service", "dispatch/facade/FleetBoardFacade", "RobotRow"), first],
    ["operator", "/fleet/missions", recordFields("dispatch-service", "dispatch/facade/FleetBoardFacade", "MissionRow"), first],
    ["operator", "/fleet/dlq", recordFields("dispatch-service", "dispatch/facade/DlqBoardFacade", "Snapshot"), (b: unknown) => b],
    ["auditor", "/custody/orders/ORD-DEMO-1", recordFields("custody-service", "custody/facade/CustodyLinkView"), first],
    ["auditor", "/custody/orders/ORD-DEMO-2/verify", recordFields("custody-service", "custody/facade/VerificationReport"), (b: unknown) => b],
  ])("%s GET %s", async (username, path, fields, sample) => {
    const { status, body } = await (await demo.as(username))("GET", path);
    expect(status).toBe(200);
    expect(keysOf(sample(body))).toEqual([...fields].sort());
  });

  it("nurse GET /orders/{id}/eta", async () => {
    const nurse = await demo.as("nurse");
    const { body } = await nurse<{ content: Order[] }>("GET", "/orders");
    const eta = await nurse("GET", `/orders/${body.content[0]!.id}/eta`);
    expect(keysOf(eta.body)).toEqual(recordFields("order-service", "order/facade/EtaView").sort());
  });

  it("errors use ApiError", async () => {
    const { status, body } = await (await demo.as("nurse"))("GET", "/pharmacy/queue");
    expect(status).toBe(403);
    expect(keysOf(body)).toEqual(recordFields("commons", "commons/dto/ApiError").sort());
  });
});

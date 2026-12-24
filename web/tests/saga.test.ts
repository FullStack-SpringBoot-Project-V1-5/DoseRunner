/** One order through the whole hospital, over HTTP, the way the app drives it. */
import { afterAll, beforeAll, expect, it } from "vitest";

import type { CustodyLink, Order, Robot, Stock } from "@/lib/contract";
import { startDemo } from "./support";

let demo: Awaited<ReturnType<typeof startDemo>>;
beforeAll(async () => {
  demo = await startDemo();
});
afterAll(() => demo.stop());

it("nurse orders, pharmacist validates, robot delivers, auditor verifies", async () => {
  const [nurse, pharmacist, auditor] = await Promise.all([demo.as("nurse"), demo.as("pharmacist"), demo.as("auditor")]);

  const placed = await nurse<Order>("POST", "/orders", { patientRef: "P-1", drugCode: "MORPH-10", qty: 2, ward: "ER" });
  expect(placed).toMatchObject({ status: 201, body: { status: "PLACED", controlled: true } });
  const { id } = placed.body;

  expect((await nurse("POST", `/pharmacy/orders/${id}/validate`)).status).toBe(403);
  expect((await pharmacist("POST", `/pharmacy/orders/${id}/validate`)).status).toBe(200);
  expect((await pharmacist("POST", `/pharmacy/orders/${id}/validate`)).status).toBe(409);

  demo.hospital.tick(Date.now() + 4_000);
  const assigned = await nurse<Order>("GET", `/orders/${id}`);
  expect(assigned.body).toMatchObject({ status: "ASSIGNED", robotId: "R-01", etaSeconds: 15 });

  expect((await pharmacist("POST", `/pharmacy/orders/${id}/pickup`, { robotId: "R-02" })).status).toBe(409);
  expect((await pharmacist("POST", `/pharmacy/orders/${id}/pickup`, { robotId: "R-01" })).status).toBe(200);
  for (let second = 0; second < 15; second++) demo.hospital.tick(Date.now());
  const robots = await pharmacist<Robot[]>("GET", "/fleet/robots");
  expect(robots.body[0]).toMatchObject({ id: "R-01", x: 5, y: 10, status: "BUSY" });

  const delivered = await nurse<Order>("POST", `/orders/${id}/delivery`, { robotId: "R-01" });
  expect(delivered.body.status).toBe("DELIVERED");
  const stock = await pharmacist<Stock[]>("GET", "/pharmacy/stock");
  expect(stock.body.find((s) => s.drugCode === "MORPH-10")).toEqual({ drugCode: "MORPH-10", available: 38, reserved: 0 });

  const chain = await auditor<CustodyLink[]>("GET", `/custody/orders/${id}`);
  expect(chain.body.map((l) => l.type)).toEqual([
    "ORDER_PLACED", "ORDER_VALIDATED", "ROBOT_ASSIGNED", "PICKUP_CONFIRMED", "DELIVERY_CONFIRMED",
  ]);
  expect((await auditor("GET", `/custody/orders/${id}/verify`)).body).toEqual({ orderId: id, valid: true, links: 5 });
});

it("gives an order back to people when no robot is free for two minutes", async () => {
  const [nurse, pharmacist] = await Promise.all([demo.as("nurse"), demo.as("pharmacist")]);
  demo.hospital.robots.forEach((robot) => (robot.status = "OFFLINE"));
  const { body } = await nurse<Order>("POST", "/orders", { patientRef: "P-2", drugCode: "PARA-500", qty: 5, ward: "ICU-1" });
  await pharmacist("POST", `/pharmacy/orders/${body.id}/validate`);
  demo.hospital.tick(Date.now() + 121_000);
  expect((await nurse<Order>("GET", `/orders/${body.id}`)).body).toMatchObject({
    status: "MANUAL_DELIVERY",
    manualDeliveryReason: "DISPATCH_TIMEOUT",
  });
});

it("refuses an order the pharmacy cannot fill", async () => {
  const nurse = await demo.as("nurse");
  const order = { patientRef: "P-3", drugCode: "VANC-1G", qty: 4, ward: "ER" };
  expect(await nurse("POST", "/orders", order)).toMatchObject({
    status: 409,
    body: { message: "Not enough stock for VANC-1G: requested 4, available 3" },
  });
});

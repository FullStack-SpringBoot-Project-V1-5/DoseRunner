/** The demo has to stay presentable on its own: people open it, look around slowly and come back later. */
import { expect, it } from "vitest";

import { Hospital } from "../demo/hospital.ts";

const START = Date.now();

function leaveAlone(hospital: Hospital, minutes: number) {
  for (let second = 1; second <= minutes * 60; second++) hospital.tick(START + second * 1000);
}

it("keeps delivering when nobody touches it", () => {
  const hospital = new Hospital(START, { traffic: true });
  leaveAlone(hospital, 30);
  const statuses = [...hospital.orders.values()].map((order) => order.status);
  // The one it starts with.
  expect(statuses.filter((status) => status === "MANUAL_DELIVERY")).toHaveLength(1);
  expect(statuses.filter((status) => status === "DELIVERED").length).toBeGreaterThan(15);
});

it("keeps running when the pharmacy is empty", () => {
  const hospital = new Hospital(START, { traffic: true });
  for (const stock of hospital.stock.values()) stock.available = 0;
  expect(() => leaveAlone(hospital, 2)).not.toThrow();
});

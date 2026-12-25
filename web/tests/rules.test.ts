import { describe, expect, it } from "vitest";

import { homeFor, sectionsFor } from "@/lib/access";
import { ApiError, isUnanswered } from "@/lib/api";
import { backendUrl } from "@/lib/backend";
import type { Drug, OrderStatus } from "@/lib/contract";
import { ago, shortId } from "@/lib/format";
import { failureReason } from "@/lib/http";
import { safeNext } from "@/lib/navigation";
import { actionsFor, manualReason, parseOrderId, toRequest, type OrderDraft } from "@/lib/orders";
import { matchText } from "@/lib/search";

describe("who can do what", () => {
  const at = (status: OrderStatus) => ({ status });

  it("offers each role only its own step", () => {
    expect(actionsFor(at("PLACED"), ["PHARMACIST"])).toEqual(["validate", "reject"]);
    expect(actionsFor(at("ASSIGNED"), ["PHARMACIST"])).toEqual(["pickup"]);
    expect(actionsFor(at("PICKED_UP"), ["NURSE"])).toEqual(["deliver"]);
    expect(actionsFor(at("PLACED"), ["NURSE"])).toEqual([]);
    expect(actionsFor(at("PICKED_UP"), ["PHARMACIST"])).toEqual([]);
    expect(actionsFor(at("DELIVERED"), ["NURSE", "PHARMACIST"])).toEqual([]);
  });

  it("lands each role on a page it can open", () => {
    expect(homeFor(["NURSE"])).toBe("/app/orders");
    expect(homeFor(["PHARMACIST"])).toBe("/app/pharmacy");
    expect(homeFor(["OPERATOR"])).toBe("/app/fleet");
    expect(homeFor(["AUDITOR"])).toBe("/app/audit");
    expect(homeFor(["ADMIN"])).toBe("/app/members");
    expect(homeFor([])).toBe("/app/no-access");
  });

  it("merges the pages of someone with two roles", () => {
    expect(sectionsFor(["NURSE", "ADMIN"]).map((s) => s.id)).toEqual(["orders", "members"]);
  });
});

describe("backendUrl", () => {
  const url = (path: string[], search = "", env = {}) => backendUrl(path, search, env)?.href ?? null;

  it("routes each prefix to its service", () => {
    expect(url(["auth", "me"])).toBe("http://localhost:8081/auth/me");
    expect(url(["pharmacy", "queue"])).toBe("http://localhost:8082/pharmacy/queue");
    expect(url(["fleet", "robots"])).toBe("http://localhost:8083/fleet/robots");
    expect(url(["custody", "public-key"], "", { CUSTODY_URL: "http://custody:1" })).toBe("http://custody:1/custody/public-key");
    expect(url(["orders"], "?status=PLACED", { DOSERUNNER_GATEWAY_URL: "http://gw", ORDER_URL: "http://no" })).toBe("http://gw/orders?status=PLACED");
  });

  it("refuses anything outside the public API", () => {
    expect(url([])).toBeNull();
    expect(url(["actuator", "env"])).toBeNull();
    expect(url(["orders", "..", "actuator"])).toBeNull();
    expect(url(["orders", "../actuator/env"])).toBe("http://localhost:8082/orders/..%2Factuator%2Fenv");
  });
});

describe("safeNext", () => {
  it("only follows paths inside the app", () => {
    expect(safeNext("/app/orders/1")).toBe("/app/orders/1");
    expect(safeNext("/app/orders?view=rejected")).toBe("/app/orders?view=rejected");
    for (const bad of [null, "", "//evil.test", "https://evil.test", "/\\evil.test", "/login", "/app/../login"]) {
      expect(safeNext(bad)).toBeNull();
    }
  });
});

describe("new order", () => {
  const drug: Drug = { code: "PARA-500", name: "Paracetamol", form: "TABLET", controlled: false };
  const draft: OrderDraft = { patientRef: " P-1 ", drug, qty: 20, ward: "ER", room: " " };

  it("trims the text and leaves out an empty room", () => {
    expect(toRequest(draft)).toEqual({ request: { patientRef: "P-1", drugCode: "PARA-500", qty: 20, ward: "ER" } });
  });

  it("limits controlled drugs to 10", () => {
    const controlled = { ...draft, drug: { ...drug, controlled: true } };
    expect(toRequest(controlled)).toEqual({ problem: "Controlled drugs are limited to 10 per order" });
    expect(toRequest({ ...controlled, qty: 10 })).toHaveProperty("request");
  });

  it("names the first missing field", () => {
    expect(toRequest({ ...draft, drug: undefined })).toEqual({ problem: "Choose a medication" });
    expect(toRequest({ ...draft, patientRef: "  " })).toEqual({ problem: "Add a patient reference" });
    expect(toRequest({ ...draft, ward: "" })).toEqual({ problem: "Choose a ward" });
    expect(toRequest({ ...draft, qty: Number.NaN })).toEqual({ problem: "Quantity must be 1 to 100" });
  });
});

describe("search", () => {
  const drugs = ["Morphine sulfate 10 mg/mL MOR-10", "Heparin 5000 IU/mL HEP-5000", "Hydromorphone 2 mg HYD-2"];
  const find = (search: string) =>
    drugs
      .map((name) => ({ name, score: matchText(name, search) }))
      .filter((hit) => hit.score > 0)
      .sort((a, b) => b.score - a.score)
      .map((hit) => hit.name.split(" ")[0]);

  it("never offers a drug that only shares scattered letters", () => {
    expect(find("hep")).toEqual(["Heparin"]);
  });

  it("puts names that start with the text first", () => {
    expect(find("morph")).toEqual(["Morphine", "Hydromorphone"]);
  });

  it("needs every word and ignores case", () => {
    expect(find("10 MORPH")).toEqual(["Morphine"]);
    expect(find("morphine heparin")).toEqual([]);
  });
});

describe("pasted order ID", () => {
  it("is found with spaces around it and in capitals, as custody-service wants it", () => {
    expect(parseOrderId(" 74FCA894-37C3-4EC8-9DE5-A9E44AB4A332\n")).toBe("74fca894-37c3-4ec8-9de5-a9e44ab4a332");
  });

  it("is not made up from something else", () => {
    expect(parseOrderId("74fca894")).toBeNull();
    expect(parseOrderId("ORD-DEMO-1")).toBeNull();
    expect(parseOrderId("new order")).toBeNull();
  });
});

describe("wording", () => {
  it("formats ages and ids", () => {
    const now = Date.parse("2026-12-24T12:00:00Z");
    expect(ago("2026-12-24T11:59:30Z", now)).toBe("now");
    expect(ago("2026-12-24T11:58:00Z", now)).toBe("2m");
    expect(ago("2026-12-24T09:30:00Z", now)).toBe("2h");
    expect(ago("2026-12-20T12:00:00Z", now)).toBe("4d");
    expect(shortId("3f9a12c4-0000-0000-0000-000000000000")).toBe("3f9a12c4");
    expect(shortId("ORD-DEMO-1")).toBe("ORD-DEMO-1");
  });

  it("explains manual deliveries", () => {
    expect(manualReason("DISPATCH_TIMEOUT")).toBe("No robot was free in time");
    expect(manualReason("MISSION_ABORTED_LOW_BATTERY")).toBe("Robot mission stopped: low battery");
  });
});

describe("failureReason", () => {
  it("says why, also when localhost refuses the connection", () => {
    // What Node throws there: the reason is only in the code of an error without a message.
    const refused = Object.assign(new AggregateError([]), { code: "ECONNREFUSED" });
    expect(failureReason(new TypeError("fetch failed", { cause: refused }))).toBe("ECONNREFUSED");
    expect(failureReason(new TypeError("fetch failed", { cause: new Error("connect timed out") }))).toBe("connect timed out");
    expect(failureReason(new Error("aborted"))).toBe("aborted");
  });
});

describe("isUnanswered", () => {
  const error = (status: number) => new ApiError({ status, message: "", traceId: null });

  it("is unsure about a write only when no service refused it", () => {
    for (const status of [0, 500, 502, 503, 504]) expect(isUnanswered(error(status))).toBe(true);
    for (const status of [400, 401, 403, 409, 429]) expect(isUnanswered(error(status))).toBe(false);
    expect(isUnanswered(null)).toBe(false);
  });
});

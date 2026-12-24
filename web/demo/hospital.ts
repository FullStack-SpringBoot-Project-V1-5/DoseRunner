/**
 * An in-memory hospital that behaves like the five DoseRunner services: same rules, same error messages, same shapes.
 *
 * Two deliberate differences, both for demos: a robot waits at the pharmacy until the pickup is confirmed (robot-sim
 * leaves as soon as it is assigned), and other nurses keep placing orders so every page has something moving on it.
 */
import { createHash, generateKeyPairSync, randomUUID, sign, verify } from "node:crypto";

import type {
  CustodyLink,
  Drug,
  Eta,
  LinkType,
  Mission,
  Order,
  OrderStatus,
  Page,
  PlaceOrder,
  Robot,
  Role,
  Stock,
  User,
  Verification,
} from "../src/lib/contract.ts";
import { ROLES } from "../src/lib/contract.ts";
import { FLOOR_HEIGHT, FLOOR_WIDTH, isWall, PHARMACY, WARDS, type Point } from "../src/lib/hospital.ts";
import { MAX_CONTROLLED_QTY, MAX_QTY } from "../src/lib/orders.ts";
import { FORMULARY } from "./formulary.ts";

export const DEV_PASSWORD = "DoseRunner-2026";
const DISPATCH_TIMEOUT_MS = 120_000;
const ASSIGN_AFTER_MS = 3_000;
/** How long the other staff leave the viewer's own orders alone. */
const PATIENCE_MS = 120_000;
const GENESIS = "0".repeat(64);

export class Refusal extends Error {
  readonly status: number;
  constructor(status: number, message: string) {
    super(message);
    this.status = status;
  }
}

type Account = User & { password: string };
type Tracked = Order & { missionId: string | null; byOthers: boolean };
type Unit = Robot & { path: Point[]; charge: number };
type Actor = { id: string };

const seedId = (n: number) => `00000000-0000-0000-0000-${String(n).padStart(12, "0")}`;
const OTHER_NURSES = [seedId(101), seedId(102), seedId(103)];
const OTHER_PHARMACIST = { id: seedId(104) };

export class Hospital {
  readonly accounts: Account[] = [];
  readonly orders = new Map<string, Tracked>();
  readonly drugs = new Map<string, Drug>();
  readonly stock = new Map<string, Stock>();
  readonly robots: Unit[] = [];
  readonly missions: Mission[] = [];
  readonly chains = new Map<string, CustodyLink[]>();

  private readonly keyPair = generateKeyPairSync("ed25519");
  private readonly traffic: boolean;
  private nextTrafficAt: number;

  constructor(now: number, options: { traffic: boolean }) {
    this.traffic = options.traffic;
    this.nextTrafficAt = now + 20_000;
    (["nurse", "pharmacist", "operator", "auditor", "admin"] as const).forEach((username, i) =>
      this.accounts.push({ id: seedId(i + 1), username, roles: [ROLES[i]!], enabled: true, password: DEV_PASSWORD }),
    );
    for (const [code, name, form, controlled, available] of FORMULARY) {
      this.drugs.set(code, { code, name, form, controlled });
      this.stock.set(code, { drugCode: code, available, reserved: 0 });
    }
    for (const [id, battery] of [["R-01", 96], ["R-02", 80], ["R-03", 61]] as const) {
      this.robots.push({ id, x: 0, y: 0, battery, status: "IDLE", path: [], charge: 0 });
    }
    if (options.traffic) this.seed(now);
  }

  // ---- identity-service

  login(username: string, password: string): Account {
    const account = this.accounts.find((a) => a.username === username.trim().toLowerCase());
    if (!account || !account.enabled || account.password !== password) {
      throw new Refusal(401, "Invalid username or password");
    }
    return account;
  }

  createUser(username: string, password: string, roles: string[]): User {
    const name = username.trim().toLowerCase();
    const problems: string[] = [];
    if (!/^[a-z0-9][a-z0-9._-]{2,31}$/.test(name)) {
      problems.push("username must be 3-32 characters: lowercase letters, digits, '.', '_' or '-'");
    }
    if (password.length < 8) problems.push("password must be at least 8 characters");
    else {
      if (!/\p{L}/u.test(password) || !/\d/.test(password)) problems.push("password must contain letters and digits");
      if (name && password.toLowerCase().includes(name)) problems.push("password must not contain the username");
    }
    if (problems.length) throw new Refusal(400, problems.join("; "));
    const parsed = parseRoles(roles);
    if (this.accounts.some((a) => a.username === name)) throw new Refusal(409, `Username already taken: ${name}`);
    const account: Account = { id: randomUUID(), username: name, roles: parsed, enabled: true, password };
    this.accounts.push(account);
    return account;
  }

  updateUser(id: string, change: { roles?: string[]; enabled?: boolean }): User {
    const account = this.accounts.find((a) => a.id === id);
    if (!account) throw new Refusal(404, `No user ${id}`);
    if (change.roles) account.roles = parseRoles(change.roles);
    if (change.enabled !== undefined) account.enabled = change.enabled;
    return account;
  }

  // ---- order-service

  place(input: PlaceOrder, nurse: Actor, now: number, byOthers = false): Tracked {
    const drug = this.drugs.get(input.drugCode);
    if (!drug) throw new Refusal(400, `Unknown drug code ${input.drugCode}`);
    if (!WARDS.some((w) => w.code === input.ward)) throw new Refusal(400, `Unknown ward ${input.ward}`);
    if (input.qty < 1 || input.qty > MAX_QTY) {
      throw new Refusal(400, `qty must be between 1 and ${MAX_QTY}, got ${input.qty}`);
    }
    if (drug.controlled && input.qty > MAX_CONTROLLED_QTY) {
      throw new Refusal(400, `Controlled substance ${drug.code} is limited to ${MAX_CONTROLLED_QTY} units per order`);
    }
    const stock = this.stock.get(drug.code)!;
    if (stock.available < input.qty) {
      throw new Refusal(
        409,
        `Not enough stock for ${drug.code}: requested ${input.qty}, available ${stock.available}`,
      );
    }
    stock.available -= input.qty;
    stock.reserved += input.qty;
    const at = new Date(now).toISOString();
    const order: Tracked = {
      id: randomUUID(),
      patientRef: input.patientRef,
      drugCode: drug.code,
      qty: input.qty,
      controlled: drug.controlled,
      ward: input.ward,
      room: input.room ?? null,
      status: "PLACED",
      nurseId: nurse.id,
      pharmacistId: null,
      rejectReason: null,
      robotId: null,
      etaSeconds: null,
      deliveredTo: null,
      manualDeliveryReason: null,
      createdAt: at,
      updatedAt: at,
      missionId: null,
      byOthers,
    };
    this.orders.set(order.id, order);
    this.record(order.id, "ORDER_PLACED", nurse.id, null, now);
    return order;
  }

  find(id: string): Tracked {
    const order = this.orders.get(id);
    if (!order) throw new Refusal(404, `Order '${id}' not found`);
    return order;
  }

  search(status: string | null, ward: string | null, page: number, size: number): Page<Order> {
    const all = [...this.orders.values()]
      .filter((o) => (!status || o.status === status) && (!ward || o.ward === ward))
      .sort((a, b) => b.createdAt.localeCompare(a.createdAt));
    return {
      content: all.slice(page * size, (page + 1) * size).map(orderView),
      page,
      size,
      totalElements: all.length,
      totalPages: Math.ceil(all.length / size),
    };
  }

  queue(): Order[] {
    return [...this.orders.values()]
      .filter((o) => o.status === "PLACED")
      .sort((a, b) => a.createdAt.localeCompare(b.createdAt))
      .map(orderView);
  }

  validate(id: string, pharmacist: Actor, now: number): Tracked {
    const order = this.find(id);
    move(order, "PLACED", "VALIDATED", now);
    order.pharmacistId = pharmacist.id;
    this.record(id, "ORDER_VALIDATED", pharmacist.id, null, now);
    return order;
  }

  reject(id: string, pharmacist: Actor, reason: string, now: number): Tracked {
    const order = this.find(id);
    move(order, "PLACED", "CANCELLED", now);
    order.pharmacistId = pharmacist.id;
    order.rejectReason = reason;
    this.release(order);
    return order;
  }

  confirmPickup(id: string, robotId: string, pharmacist: Actor, now: number): Tracked {
    const order = this.find(id);
    requireRobot(order, "ASSIGNED", "PICKED_UP", robotId);
    move(order, "ASSIGNED", "PICKED_UP", now);
    this.stock.get(order.drugCode)!.reserved -= order.qty;
    const robot = this.robots.find((r) => r.id === robotId)!;
    robot.path = route(robot, WARDS.find((w) => w.code === order.ward)!);
    this.record(id, "PICKUP_CONFIRMED", pharmacist.id, robotId, now);
    return order;
  }

  confirmDelivery(id: string, robotId: string, nurse: Actor, now: number): Tracked {
    const order = this.find(id);
    requireRobot(order, "PICKED_UP", "DELIVERED", robotId);
    move(order, "PICKED_UP", "DELIVERED", now);
    order.deliveredTo = nurse.id;
    const mission = this.missions.find((m) => m.id === order.missionId);
    if (mission) mission.status = "COMPLETED";
    const robot = this.robots.find((r) => r.id === robotId)!;
    robot.path = route(robot, PHARMACY);
    if (robot.path.length === 0) robot.status = "IDLE";
    this.record(id, "DELIVERY_CONFIRMED", nurse.id, robotId, now);
    return order;
  }

  eta(id: string): Eta {
    const order = this.find(id);
    const base = { orderId: order.id, status: order.status, robotId: order.robotId };
    switch (order.status) {
      case "PLACED":
      case "VALIDATED": {
        const [robot] = this.idleRobots();
        const seconds = route(PHARMACY, WARDS.find((w) => w.code === order.ward)!).length;
        return robot
          ? { ...base, source: "DISPATCH_ESTIMATE", etaSeconds: seconds, robotId: robot.id, message: "Estimated by dispatch" }
          : { ...base, source: "UNAVAILABLE", etaSeconds: null, robotId: null, message: "No robot free yet, order queued" };
      }
      case "ASSIGNED":
        return { ...base, source: "ASSIGNED_ROBOT", etaSeconds: order.etaSeconds, message: `Robot ${order.robotId} assigned` };
      case "PICKED_UP":
        return { ...base, source: "ASSIGNED_ROBOT", etaSeconds: order.etaSeconds, message: `Robot ${order.robotId} is on the way` };
      default:
        return { ...base, source: "NOT_APPLICABLE", etaSeconds: null, message: "No robot delivery pending" };
    }
  }

  updateDrug(code: string, change: Omit<Drug, "code">): Drug {
    if (!this.drugs.has(code)) throw new Refusal(404, `Drug '${code}' not found`);
    const drug = { code, ...change };
    this.drugs.set(code, drug);
    return drug;
  }

  // ---- custody-service

  chain(orderId: string): CustodyLink[] {
    const links = this.chains.get(orderId);
    if (!links) throw new Refusal(404, `no custody record for order ${orderId}`);
    return links;
  }

  verify(orderId: string): Verification {
    const links = this.chain(orderId);
    let previous = GENESIS;
    for (const link of links) {
      const broken = (reason: string) => ({ orderId, valid: false, links: links.length, brokenAtSeq: link.seq, reason });
      if (link.prevHash !== previous) {
        return broken(`prevHash does not match the hash of link ${link.seq - 1}${link.seq === 1 ? " (genesis)" : ""}`);
      }
      if (!verify(null, signedBytes(orderId, link), this.keyPair.publicKey, Buffer.from(link.signature, "hex"))) {
        return broken("Ed25519 signature does not match the link content");
      }
      previous = linkHash(orderId, link);
    }
    return { orderId, valid: true, links: links.length };
  }

  publicKey(): string {
    return this.keyPair.publicKey.export({ format: "der", type: "spki" }).subarray(-32).toString("base64");
  }

  private record(orderId: string, type: LinkType, actorId: string, robotId: string | null, at: number): void {
    const links = this.chains.get(orderId) ?? [];
    const last = links.at(-1);
    const link: CustodyLink = {
      seq: links.length + 1,
      type,
      eventId: randomUUID(),
      actorId,
      robotId,
      ts: new Date(at).toISOString(),
      payloadHash: "",
      prevHash: last ? linkHash(orderId, last) : GENESIS,
      signature: "",
    };
    link.payloadHash = sha256(`${link.eventId}|${type}|${orderId}`);
    link.signature = sign(null, signedBytes(orderId, link), this.keyPair.privateKey).toString("hex");
    this.chains.set(orderId, [...links, link]);
  }

  // ---- dispatch-service and robot-sim

  private idleRobots(): Unit[] {
    return this.robots.filter((r) => r.status === "IDLE" && r.battery >= 15);
  }

  private release(order: Order): void {
    const stock = this.stock.get(order.drugCode)!;
    stock.reserved -= order.qty;
    stock.available += order.qty;
  }

  /** One second of hospital life. */
  tick(now: number): void {
    for (const robot of this.robots) {
      const next = robot.path.shift();
      if (next) {
        robot.x = next.x;
        robot.y = next.y;
        robot.charge -= 1;
      } else if (robot.status === "IDLE") {
        robot.charge += 2;
      }
      if (Math.abs(robot.charge) >= 5) {
        robot.battery = Math.min(100, Math.max(5, robot.battery + Math.sign(robot.charge)));
        robot.charge = 0;
      }
      const atPharmacy = robot.x === PHARMACY.x && robot.y === PHARMACY.y;
      const onMission = this.missions.some((m) => m.robotId === robot.id && m.status === "ASSIGNED");
      if (robot.status === "BUSY" && atPharmacy && !onMission) robot.status = "IDLE";
    }

    for (const order of this.orders.values()) {
      if (order.status !== "VALIDATED") continue;
      const waited = now - Date.parse(order.updatedAt);
      const [robot] = this.idleRobots();
      if (robot && waited >= ASSIGN_AFTER_MS) this.assign(order, robot, now);
      else if (waited >= DISPATCH_TIMEOUT_MS) {
        move(order, "VALIDATED", "MANUAL_DELIVERY", now);
        order.manualDeliveryReason = "DISPATCH_TIMEOUT";
        this.release(order);
      }
    }

    if (this.traffic) this.otherStaff(now);
  }

  private assign(order: Tracked, robot: Unit, now: number): void {
    const mission: Mission = { id: randomUUID(), orderId: order.id, robotId: robot.id, status: "ASSIGNED" };
    this.missions.push(mission);
    move(order, "VALIDATED", "ASSIGNED", now);
    order.robotId = robot.id;
    order.missionId = mission.id;
    order.etaSeconds = route(PHARMACY, WARDS.find((w) => w.code === order.ward)!).length;
    robot.status = "BUSY";
    this.record(order.id, "ROBOT_ASSIGNED", "dispatch-service", robot.id, now);
  }

  /**
   * Colleagues of the person looking at the demo. They always leave that person a free robot, and take over the orders
   * that person forgot: otherwise those would hold every robot.
   */
  private otherStaff(now: number): void {
    const orders = [...this.orders.values()];
    let free = this.idleRobots().length - orders.filter((o) => o.status === "VALIDATED").length;
    for (const order of orders) {
      const waited = now - Date.parse(order.updatedAt) - (order.byOthers ? 0 : PATIENCE_MS);
      const robot = this.robots.find((r) => r.id === order.robotId);
      if (order.status === "PLACED" && waited > 75_000 && free > 1) {
        this.validate(order.id, OTHER_PHARMACIST, now);
        free -= 1;
      } else if (order.status === "ASSIGNED" && waited > 25_000) {
        this.confirmPickup(order.id, order.robotId!, OTHER_PHARMACIST, now);
      } else if (order.status === "PICKED_UP" && robot?.path.length === 0 && waited > 45_000) {
        this.confirmDelivery(order.id, robot.id, { id: order.byOthers ? order.nurseId : pick(OTHER_NURSES) }, now);
      }
    }
    if (now >= this.nextTrafficAt) {
      this.nextTrafficAt = now + 40_000;
      if (orders.filter((o) => o.byOthers && o.status === "PLACED").length < 5) this.randomOrder(now);
    }
  }

  private randomOrder(at: number): void {
    const available = [...this.stock.values()].filter((s) => s.available > 10);
    if (available.length === 0) return;
    const drug = this.drugs.get(pick(available).drugCode)!;
    this.place(
      {
        patientRef: `P-${1000 + Math.floor(Math.random() * 9000)}`,
        drugCode: drug.code,
        qty: 1 + Math.floor(Math.random() * (drug.controlled ? 2 : 4)),
        ward: pick(WARDS).code,
        room: String(100 + Math.floor(Math.random() * 40)),
      },
      { id: pick(OTHER_NURSES) },
      at,
      true,
    );
  }

  private seed(now: number): void {
    const minutes = (n: number) => now - n * 60_000;
    const nurse = { id: seedId(1) };
    const pharmacist = { id: seedId(2) };
    const start = (drugCode: string, qty: number, ward: string, room: string, patientRef: string, at: number) =>
      this.place({ drugCode, qty, ward, room, patientRef }, nurse, at);
    const [r1, r2] = this.robots as [Unit, Unit];

    for (const [i, drugCode] of ["PARA-500", "CEFT-1G", "INSU-100", "ENOX-40", "OXYC-5", "ONDA-4"].entries()) {
      const at = 400 - i * 55;
      const order = start(drugCode, 1 + (i % 3), WARDS[i]!.code, String(204 + i), `P-${2041 + i * 37}`, minutes(at));
      this.validate(order.id, pharmacist, minutes(at - 4));
      this.assign(order, r1, minutes(at - 4.1));
      this.confirmPickup(order.id, r1.id, pharmacist, minutes(at - 7));
      this.confirmDelivery(order.id, r1.id, nurse, minutes(at - 8));
    }
    r1.path = [];

    const refused = start("FENT-50", 8, "ONCO-1", "118", "P-3307", minutes(96));
    this.reject(refused.id, pharmacist, "Dose too high for this patient. Please check with the prescriber.", minutes(91));

    const manual = start("VANC-1G", 1, "SURG-2", "311", "P-2950", minutes(52));
    this.validate(manual.id, pharmacist, minutes(49));
    move(manual, "VALIDATED", "MANUAL_DELIVERY", minutes(47));
    manual.manualDeliveryReason = "DISPATCH_TIMEOUT";
    this.release(manual);

    const arriving = start("MORPH-10", 2, "ICU-1", "12", "P-4418", minutes(9));
    this.validate(arriving.id, pharmacist, minutes(6));
    this.assign(arriving, r1, minutes(5.9));
    this.confirmPickup(arriving.id, r1.id, pharmacist, now - 4_000);
    r1.path.splice(0, 4).forEach((p) => Object.assign(r1, p));

    const loading = start("HEPA-5K", 3, "CARDIO-2", "207", "P-4502", minutes(7));
    this.validate(loading.id, pharmacist, now - 8_000);
    this.assign(loading, r2, now - 5_000);

    start("KETA-50", 1, "ER", "3", "P-4533", minutes(5));
    start("AMOX-500", 4, "PEDS-3", "15", "P-4540", minutes(2));
    this.randomOrder(minutes(3));
    this.randomOrder(minutes(1));

    for (const [id, days] of [["ORD-DEMO-1", 2], ["ORD-DEMO-2", 1]] as const) {
      const at = now - days * 86_400_000;
      this.record(id, "ORDER_PLACED", "nurse-07", null, at);
      this.record(id, "ORDER_VALIDATED", "pharm-02", null, at + 240_000);
      this.record(id, "ROBOT_ASSIGNED", "dispatch-service", "R-01", at + 250_000);
      this.record(id, "PICKUP_CONFIRMED", "pharm-02", "R-01", at + 420_000);
      this.record(id, "DELIVERY_CONFIRMED", "nurse-07", "R-01", at + 780_000);
    }
    // Someone edited the pickup after it was signed: the audit page must catch it.
    this.chains.get("ORD-DEMO-2")![3]!.actorId = "pharm-09";
  }
}

function pick<T>(items: readonly T[]): T {
  return items[Math.floor(Math.random() * items.length)]!;
}

function parseRoles(names: string[]): Role[] {
  if (names.length === 0) throw new Refusal(400, "Validation failed");
  return names.map((name) => {
    const role = ROLES.find((r) => r === name.trim().toUpperCase());
    if (!role) throw new Refusal(400, "Invalid request");
    return role;
  });
}

function move(order: Tracked, from: OrderStatus, to: OrderStatus, now: number): void {
  if (order.status !== from) throw new Refusal(409, `Order ${order.id} cannot move from ${order.status} to ${to}`);
  order.status = to;
  order.updatedAt = new Date(now).toISOString();
}

function requireRobot(order: Tracked, from: OrderStatus, to: OrderStatus, robotId: string): void {
  if (order.status !== from) throw new Refusal(409, `Order ${order.id} cannot move from ${order.status} to ${to}`);
  if (order.robotId !== robotId) {
    throw new Refusal(409, `robot ${robotId} is not the assigned robot ${order.robotId}`);
  }
}

export function orderView(order: Tracked): Order {
  const { missionId, byOthers, ...view } = order;
  return view;
}

export function robotView({ id, x, y, battery, status }: Unit): Robot {
  return { id, x, y, battery, status };
}

export function userView({ id, username, roles, enabled }: User): User {
  return { id, username, roles, enabled };
}

/** Shortest walk between two cells, without the starting cell. */
export function route(from: Point, to: Point): Point[] {
  const key = (p: Point) => p.y * FLOOR_WIDTH + p.x;
  const cameFrom = new Map<number, Point | null>([[key(from), null]]);
  const frontier: Point[] = [{ x: from.x, y: from.y }];
  for (let here = frontier.shift(); here; here = frontier.shift()) {
    if (here.x === to.x && here.y === to.y) {
      const path: Point[] = [];
      for (let step: Point | null = here; step && key(step) !== key(from); step = cameFrom.get(key(step)) ?? null) {
        path.unshift(step);
      }
      return path;
    }
    for (const [dx, dy] of [[1, 0], [0, 1], [-1, 0], [0, -1]] as const) {
      const next = { x: here.x + dx, y: here.y + dy };
      const inside = next.x >= 0 && next.y >= 0 && next.x < FLOOR_WIDTH && next.y < FLOOR_HEIGHT;
      if (!inside || isWall(next) || cameFrom.has(key(next))) continue;
      cameFrom.set(key(next), here);
      frontier.push(next);
    }
  }
  throw new Error(`No way from ${from.x},${from.y} to ${to.x},${to.y}`);
}

const sha256 = (data: string | Buffer) => createHash("sha256").update(data).digest("hex");

function signedBytes(orderId: string, link: CustodyLink): Buffer {
  const { eventId, seq, type, actorId, robotId, ts, payloadHash, prevHash } = link;
  return Buffer.from(JSON.stringify([orderId, eventId, seq, type, actorId, robotId, ts, payloadHash, prevHash]));
}

function linkHash(orderId: string, link: CustodyLink): string {
  return sha256(Buffer.concat([signedBytes(orderId, link), Buffer.from(link.signature, "hex")]));
}

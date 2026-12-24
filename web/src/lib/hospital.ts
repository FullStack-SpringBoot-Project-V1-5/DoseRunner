/**
 * The hospital floor. No service exposes the wards or the map over REST, so they are mirrored here from
 * order-service's V2__seed_formulary.sql and dispatch-service's routing/floor.txt. tests/contract.test.ts fails when
 * either file changes without this one.
 */
export const FLOOR_WIDTH = 40;
export const FLOOR_HEIGHT = 25;

export interface Point {
  x: number;
  y: number;
}

export interface Ward extends Point {
  code: string;
  name: string;
}

export const PHARMACY: Ward = { code: "PHARMACY", name: "Central pharmacy", x: 0, y: 0 };

export const WARDS: readonly Ward[] = [
  { code: "CARDIO-2", name: "Cardiology, 2nd floor", x: 12, y: 3 },
  { code: "ICU-1", name: "Intensive care unit", x: 20, y: 2 },
  { code: "ER", name: "Emergency room", x: 5, y: 10 },
  { code: "PEDS-3", name: "Paediatrics, 3rd floor", x: 8, y: 15 },
  { code: "ONCO-1", name: "Oncology", x: 18, y: 12 },
  { code: "SURG-2", name: "Surgery, 2nd floor", x: 25, y: 8 },
  { code: "MAT-1", name: "Maternity", x: 3, y: 18 },
];

/** The wards as choices for a Picker. */
export const WARD_OPTIONS = WARDS.map((ward) => ({ value: ward.code, label: ward.name, detail: ward.code }));

export interface Wall {
  from: Point;
  to: Point;
}

/** Straight runs of blocked cells, both ends included. */
export const WALLS: readonly Wall[] = [
  { from: { x: 10, y: 0 }, to: { x: 10, y: 6 } },
  { from: { x: 10, y: 8 }, to: { x: 10, y: 8 } },
  { from: { x: 10, y: 11 }, to: { x: 19, y: 11 } },
  { from: { x: 21, y: 11 }, to: { x: 30, y: 11 } },
];

export function isWall({ x, y }: Point): boolean {
  return WALLS.some((w) => x >= w.from.x && x <= w.to.x && y >= w.from.y && y <= w.to.y);
}

export function wardName(code: string): string {
  return WARDS.find((w) => w.code === code)?.name ?? code;
}

/** What a point is next to, for people: robots report grid cells, not places. */
export function placeName(point: Point): string {
  const here = [PHARMACY, ...WARDS].find((w) => w.x === point.x && w.y === point.y);
  return here ? here.name : `Corridor ${point.x}, ${point.y}`;
}

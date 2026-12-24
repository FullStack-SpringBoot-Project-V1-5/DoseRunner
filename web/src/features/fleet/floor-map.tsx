"use client";

import { motion } from "motion/react";

import type { Robot } from "@/lib/contract";
import { FLOOR_HEIGHT, FLOOR_WIDTH, PHARMACY, WALLS, WARDS } from "@/lib/hospital";

/** Drawing units per grid cell. Text needs normal font sizes; at one unit per cell the letters collide. */
const CELL = 20;
const WIDTH = FLOOR_WIDTH * CELL;
const HEIGHT = FLOOR_HEIGHT * CELL;
/** Room around the grid, so a busy robot at the pharmacy in the corner cell pulses inside the outline. */
const EDGE = 24;
const at = (cell: number) => (cell + 0.5) * CELL;

const COLOR: Record<Robot["status"], { fill: string; text: string }> = {
  IDLE: { fill: "var(--color-fg-2)", text: "var(--color-canvas)" },
  BUSY: { fill: "var(--color-accent)", text: "white" },
  OFFLINE: { fill: "var(--color-red)", text: "var(--color-canvas)" },
};
const PILL = { x: -20, y: -11, width: 40, height: 22, rx: 11 };

/** Robots parked on the same cell stand side by side. */
function withSlots(robots: readonly Robot[]) {
  const taken = new Map<string, number>();
  return robots.map((robot) => {
    const cell = `${robot.x},${robot.y}`;
    const slot = taken.get(cell) ?? 0;
    taken.set(cell, slot + 1);
    return { robot, x: at(robot.x + slot * 2.2), y: at(robot.y) };
  });
}

/** The hospital floor. Positions arrive every two seconds and robots glide between them. */
export function FloorMap({ robots, highlighted, onHighlight }: {
  robots: readonly Robot[];
  highlighted: string | null;
  onHighlight: (id: string | null) => void;
}) {
  return (
    <svg
      viewBox={`${-EDGE - 1} ${-EDGE - 1} ${WIDTH + EDGE * 2 + 2} ${HEIGHT + EDGE * 2 + 2}`}
      className="block max-h-full w-full min-w-[640px] font-sans font-medium"
      role="img"
      aria-label={`Floor map. ${robots.map((r) => `${r.id} at ${r.x}, ${r.y}, ${r.status.toLowerCase()}`).join(". ")}`}
    >
      <defs>
        <pattern id="cells" width={CELL} height={CELL} patternUnits="userSpaceOnUse">
          <circle cx={CELL / 2} cy={CELL / 2} r="0.9" fill="rgb(255 255 255 / 0.13)" />
        </pattern>
      </defs>
      <rect
        x={-EDGE}
        y={-EDGE}
        width={WIDTH + EDGE * 2}
        height={HEIGHT + EDGE * 2}
        rx="20"
        fill="rgb(255 255 255 / 0.012)"
        stroke="var(--color-line)"
      />
      <rect width={WIDTH} height={HEIGHT} fill="url(#cells)" />

      {WALLS.map(({ from, to }) => (
        <rect
          key={`${from.x},${from.y}`}
          x={from.x * CELL + 5}
          y={from.y * CELL + 5}
          width={(to.x - from.x + 1) * CELL - 10}
          height={(to.y - from.y + 1) * CELL - 10}
          rx="5"
          fill="#2b2d31"
        />
      ))}

      {[PHARMACY, ...WARDS].map((place) => {
        const home = place === PHARMACY;
        return (
          <g key={place.code} transform={`translate(${at(place.x)} ${at(place.y)})`}>
            <title>{place.name}</title>
            <rect
              x="-17"
              y="-17"
              width="34"
              height="34"
              rx="9"
              fill={home ? "rgb(94 106 210 / 0.18)" : "rgb(255 255 255 / 0.05)"}
              stroke={home ? "rgb(94 106 210 / 0.7)" : "rgb(255 255 255 / 0.24)"}
            />
            <text x={home ? -16 : 0} y="33" textAnchor={home ? "start" : "middle"} fontSize="12" fill="var(--color-fg-3)">
              {home ? "Pharmacy" : place.code}
            </text>
          </g>
        );
      })}

      {withSlots(robots).map(({ robot, x, y }) => (
        <motion.g
          key={robot.id}
          initial={false}
          animate={{ x, y }}
          transition={{ duration: 2, ease: "linear" }}
          onPointerEnter={() => onHighlight(robot.id)}
          onPointerLeave={() => onHighlight(null)}
        >
          {robot.status === "BUSY" && (
            <rect
              {...PILL}
              fill={COLOR.BUSY.fill}
              className="animate-ping-soft [--ping-to:1.5] [transform-box:fill-box] [transform-origin:center] motion-reduce:hidden"
            />
          )}
          <rect
            {...PILL}
            fill={COLOR[robot.status].fill}
            stroke={highlighted === robot.id ? "white" : "var(--color-panel)"}
            strokeWidth="2"
            className="transition-[stroke] duration-100"
          />
          <text y="4" textAnchor="middle" fontSize="11.5" fontWeight="590" fill={COLOR[robot.status].text}>
            {robot.id}
          </text>
        </motion.g>
      ))}
    </svg>
  );
}

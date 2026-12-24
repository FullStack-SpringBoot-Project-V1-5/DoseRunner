"use client";

import { clsx } from "clsx";
import { useState, type ReactNode } from "react";

import { RobotIcon } from "@/components/icons";
import { useHasRole } from "@/components/shell/context";
import { PageHeader } from "@/components/shell/page";
import { CopyButton, Count, EmptyState, LoadError, SkeletonRows } from "@/components/ui/bits";
import type { DeadLetters, Mission, Robot } from "@/lib/contract";
import { formatExactTime, shortId } from "@/lib/format";
import { placeName } from "@/lib/hospital";
import { useDeadLetters, useMissions, useOutOfDate, useRobots } from "@/lib/queries";
import { FloorMap } from "./floor-map";

const STATUS: Record<Robot["status"], { label: string; dot: string }> = {
  IDLE: { label: "Ready", dot: "bg-fg-2" },
  BUSY: { label: "On a mission", dot: "bg-accent" },
  OFFLINE: { label: "Offline", dot: "bg-red" },
};

export function Fleet() {
  const operator = useHasRole("OPERATOR");
  const { data: robots, error, refetch } = useRobots();
  const { data: missions } = useMissions(operator);
  const { data: deadLetters } = useDeadLetters(operator);
  const outOfDate = useOutOfDate();
  const [highlighted, setHighlighted] = useState<string | null>(null);

  return (
    <>
      <PageHeader icon={<RobotIcon />} title="Fleet">
        {robots && !outOfDate && (
          <span className="flex items-center gap-2 text-mini text-fg-3">
            <span className="relative flex size-1.5">
              <span className="absolute inset-0 animate-ping-soft rounded-full bg-green motion-reduce:hidden" />
              <span className="relative size-1.5 rounded-full bg-green" />
            </span>
            Live
          </span>
        )}
      </PageHeader>
      {!robots ? (
        error ? <LoadError error={error} retry={() => void refetch()} /> : <SkeletonRows />
      ) : robots.length === 0 ? (
        <EmptyState icon={<RobotIcon />} title="No robots yet">
          Robots appear here once dispatch knows about them.
        </EmptyState>
      ) : (
        <div className="flex min-h-0 flex-1 overflow-y-auto max-xl:flex-col xl:overflow-hidden">
          <div className="grid min-w-0 flex-1 place-items-center overflow-x-auto p-6 max-xl:shrink-0 max-xl:flex-none max-xl:place-items-start max-sm:p-3">
            <FloorMap robots={robots} highlighted={highlighted} onHighlight={setHighlighted} />
          </div>
          <aside className="w-[300px] shrink-0 overflow-y-auto border-line max-xl:w-full max-xl:border-t xl:border-l">
            <Panel title="Robots" count={robots.length}>
              {robots.map((robot) => (
                <RobotRow key={robot.id} robot={robot} highlighted={highlighted === robot.id} onHighlight={setHighlighted} />
              ))}
            </Panel>
            {missions && (
              <Panel title="Active missions" count={missions.length}>
                {missions.length === 0 && <p className="px-2 py-1 text-fg-3">No robot has a mission right now.</p>}
                {missions.map((mission) => (
                  <MissionRow key={mission.id} mission={mission} />
                ))}
              </Panel>
            )}
            {deadLetters && (
              <Panel title="Dead-letter queue">
                <DeadLetterStatus {...deadLetters} />
              </Panel>
            )}
          </aside>
        </div>
      )}
    </>
  );
}

function Panel({ title, count, children }: { title: string; count?: number; children: ReactNode }) {
  return (
    <section className="border-b border-line p-3 last:border-0">
      <h2 className="flex items-center gap-2 px-2 pt-1 pb-2 text-mini font-medium text-fg-3">
        {title}
        {count !== undefined && <Count>{count}</Count>}
      </h2>
      {children}
    </section>
  );
}

function RobotRow({ robot, highlighted, onHighlight }: {
  robot: Robot;
  highlighted: boolean;
  onHighlight: (id: string | null) => void;
}) {
  const status = STATUS[robot.status];
  return (
    <div
      onPointerEnter={() => onHighlight(robot.id)}
      onPointerLeave={() => onHighlight(null)}
      className={clsx("rounded-lg px-2 py-2 transition-colors duration-100", highlighted && "bg-hover")}
    >
      <div className="flex items-center gap-2">
        <span className={clsx("size-2 rounded-full", status.dot)} />
        <span className="font-medium text-fg">{robot.id}</span>
        <span className="text-fg-3">{status.label}</span>
        <Battery level={robot.battery} />
      </div>
      <p className="mt-0.5 pl-4 text-mini text-fg-3">{placeName(robot)}</p>
    </div>
  );
}

/** robot-sim stops a robot below 5 %, so red starts early enough to act. */
function Battery({ level }: { level: number }) {
  const color = level < 15 ? "bg-red" : level < 35 ? "bg-orange" : "bg-green";
  return (
    <span className="ml-auto flex items-center gap-1.5" role="img" aria-label={`Battery ${level} percent`}>
      <span className="tabular text-mini text-fg-3">{level}%</span>
      <span className="flex h-2.5 w-[22px] rounded-[3px] border border-white/20 p-px">
        <span className={clsx("rounded-[1.5px] transition-[width] duration-500", color)} style={{ width: `${level}%` }} />
      </span>
    </span>
  );
}

function MissionRow({ mission }: { mission: Mission }) {
  return (
    <div className="flex h-8 items-center gap-2 rounded-lg px-2">
      <span className="font-medium text-fg">{mission.robotId}</span>
      <span className="text-fg-3">assigned to</span>
      <span className="font-mono text-mini text-fg-2">{shortId(mission.orderId)}</span>
      <span className="ml-auto">
        <CopyButton value={mission.orderId} label="Copy order ID" />
      </span>
    </div>
  );
}

function DeadLetterStatus({ status, count, checkedAt }: DeadLetters) {
  const text =
    count === null ? status : count === 0 ? "Empty. Every message was delivered." : `${count} undelivered. Check the service logs for the cause.`;
  return (
    <p className="px-2 pb-1 text-fg-2" title={checkedAt ? `Checked ${formatExactTime(checkedAt)}` : undefined}>
      <span className={clsx("mr-2 inline-block size-2 rounded-full", count === 0 ? "bg-green" : count === null ? "bg-fg-3" : "bg-red")} />
      {text}
    </p>
  );
}

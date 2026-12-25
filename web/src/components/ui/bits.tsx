"use client";

import { clsx } from "clsx";
import { motion } from "motion/react";
import Link from "next/link";
import { useId, useState, type ComponentProps, type ReactNode } from "react";
import { toast } from "sonner";

import { CheckIcon, CopyIcon } from "@/components/icons";
import { ApiError } from "@/lib/api";
import { Button, IconButton } from "./button";

/** A small rounded property, like a ward or a robot on a row. */
export function Chip({ className, ...props }: ComponentProps<"span">) {
  return (
    <span
      {...props}
      className={clsx(
        "inline-flex h-6 shrink-0 items-center gap-1.5 rounded-full border border-line px-2 text-mini text-fg-3 [&_svg]:size-3.5",
        className,
      )}
    />
  );
}

/** Never cut, and never broken inside the strength: "10" on one line and "mg/mL" on the next invites a misreading. */
export function DrugName({ children: name }: { children: string }) {
  const strengthAt = name.search(/\d/);
  if (strengthAt < 1) return name;
  return (
    <>
      {name.slice(0, strengthAt)}
      <span className="whitespace-nowrap">{name.slice(strengthAt)}</span>
    </>
  );
}

export function ControlledTag({ compact = false }: { compact?: boolean }) {
  return (
    <Chip title="Controlled substance">
      <span className="size-2 rounded-full bg-red" />
      <span className={compact ? "max-sm:sr-only" : undefined}>Controlled</span>
    </Chip>
  );
}

export function Count({ children }: { children: ReactNode }) {
  return <span className="tabular text-fg-3">{children}</span>;
}

const AVATAR_COLORS = ["#5e6ad2", "#26b5ce", "#4cb782", "#d38645", "#b76bd0", "#4e88d9"];

export function Avatar({ name, size = 18 }: { name: string; size?: number }) {
  const hash = [...name].reduce((sum, char) => (sum * 31 + char.charCodeAt(0)) >>> 0, 7);
  return (
    <span
      aria-hidden="true"
      className="inline-flex shrink-0 items-center justify-center rounded-full font-semibold text-white uppercase"
      style={{ width: size, height: size, fontSize: size * 0.46, background: AVATAR_COLORS[hash % AVATAR_COLORS.length] }}
    >
      {name.charAt(0)}
    </span>
  );
}

export interface Tab<Id extends string> {
  id: Id;
  label: string;
  count?: number;
}

/** Pill tabs. The highlight slides to the chosen one. */
export function Tabs<Id extends string>({ tabs, value, onChange, label }: {
  tabs: readonly Tab<Id>[];
  value: Id;
  onChange: (id: Id) => void;
  label: string;
}) {
  const highlight = useId();
  return (
    <div role="group" aria-label={label} className="flex gap-1">
      {tabs.map((tab) => {
        const selected = tab.id === value;
        return (
          <button
            key={tab.id}
            type="button"
            aria-pressed={selected}
            onClick={() => onChange(tab.id)}
            className={clsx(
              "relative inline-flex h-7 items-center gap-1.5 rounded-full border px-3 text-mini font-medium whitespace-nowrap transition-colors duration-100",
              selected ? "border-transparent text-fg" : "border-line text-fg-3 hover:text-fg-2",
            )}
          >
            {selected && (
              <motion.span
                layoutId={highlight}
                className="absolute -inset-px rounded-full border border-line-strong bg-active"
                transition={{ type: "spring", bounce: 0.12, duration: 0.35 }}
              />
            )}
            <span className="relative">{tab.label}</span>
            {tab.count !== undefined && <span className="tabular relative text-fg-3">{tab.count}</span>}
          </button>
        );
      })}
    </div>
  );
}

export function CopyButton({ value, label }: { value: string; label: string }) {
  const [copied, setCopied] = useState(false);
  return (
    <IconButton
      label={label}
      className="size-6"
      onClick={async () => {
        try {
          await navigator.clipboard.writeText(value);
        } catch {
          toast.error("Your browser blocked the clipboard");
          return;
        }
        setCopied(true);
        setTimeout(() => setCopied(false), 1_400);
      }}
    >
      {copied ? <CheckIcon className="text-green" /> : <CopyIcon />}
    </IconButton>
  );
}

const FIELD =
  "w-full rounded-lg border border-line-strong bg-white/[0.03] px-3 text-ui text-fg placeholder:text-fg-3 transition-colors duration-100 hover:border-white/15 focus-visible:border-accent focus-visible:outline-none disabled:opacity-50";

export function Input({ className, ...props }: ComponentProps<"input">) {
  return <input {...props} className={clsx(FIELD, "h-9", className)} />;
}

export function Textarea({ className, ...props }: ComponentProps<"textarea">) {
  return <textarea {...props} className={clsx(FIELD, "min-h-20 resize-none py-2", className)} />;
}

export function Field({ label, hint, children }: { label: string; hint?: string; children: ReactNode }) {
  return (
    <label className="block">
      <span className="mb-1.5 block text-mini font-medium text-fg-2">{label}</span>
      {children}
      {hint && <span className="mt-1.5 block text-mini text-fg-3">{hint}</span>}
    </label>
  );
}

export function Switch({ checked, onChange, label }: { checked: boolean; onChange: (checked: boolean) => void; label: string }) {
  return (
    <button
      type="button"
      role="switch"
      aria-checked={checked}
      aria-label={label}
      onClick={() => onChange(!checked)}
      className={clsx("h-[18px] w-[30px] shrink-0 rounded-full p-0.5 transition-colors duration-150", checked ? "bg-accent" : "bg-white/15")}
    >
      <span className={clsx("block size-3.5 rounded-full bg-white transition-transform duration-150 ease-out-quad", checked && "translate-x-3")} />
    </button>
  );
}

export function EmptyState({ icon, title, children }: { icon: ReactNode; title: string; children?: ReactNode }) {
  return (
    <div className="flex animate-fade-in flex-col items-center px-6 py-20 text-center">
      <span className="mb-4 text-fg-4 [&_svg]:size-8 [&_svg]:stroke-1">{icon}</span>
      <p className="font-medium text-fg">{title}</p>
      {children && <div className="mt-1 max-w-[320px] text-balance text-fg-3">{children}</div>}
    </div>
  );
}

export function TextLink({ className, ...link }: ComponentProps<typeof Link>) {
  return <Link {...link} className={clsx("text-accent-fg transition-colors duration-100 hover:text-fg", className)} />;
}

/** What a page shows when its data did not load. */
export function LoadError({ error, retry }: { error: Error; retry: () => void }) {
  const traceId = error instanceof ApiError ? error.traceId : null;
  return (
    <div role="alert" className="flex flex-col items-center px-6 py-20 text-center">
      <p className="font-medium text-fg">{error.message}</p>
      {traceId && <p className="mt-1 font-mono text-micro text-fg-3">Trace {traceId}</p>}
      <Button size="sm" className="mt-4" onClick={retry}>
        Try again
      </Button>
    </div>
  );
}

export function SkeletonRows({ rows = 6 }: { rows?: number }) {
  return (
    <div role="status" aria-label="Loading" className="px-4 py-2">
      {Array.from({ length: rows }, (_, i) => (
        <div key={i} className="flex h-11 animate-shimmer items-center gap-3" style={{ animationDelay: `${i * 90}ms` }}>
          <span className="size-3.5 rounded-full bg-active" />
          <span className="h-2.5 rounded-full bg-active" style={{ width: `${46 - ((i * 13) % 24)}%` }} />
          <span className="ml-auto h-2.5 w-16 rounded-full bg-active" />
        </div>
      ))}
    </div>
  );
}

"use client";

import { clsx } from "clsx";
import { AnimatePresence, motion } from "motion/react";
import { useState } from "react";

import { AlertIcon, ChainIcon, CheckIcon, ChevronRightIcon, CloseIcon, ShieldIcon } from "@/components/icons";
import { usePersonName } from "@/components/shell/context";
import { PageHeader, Scroll } from "@/components/shell/page";
import { CopyButton, EmptyState, LoadError, SkeletonRows, TextLink } from "@/components/ui/bits";
import { isUnknownId } from "@/lib/api";
import type { CustodyLink, LinkType, Verification } from "@/lib/contract";
import { formatExactTime, shortId } from "@/lib/format";
import { parseOrderId } from "@/lib/orders";
import { useCustodyChain, useVerification } from "@/lib/queries";

const LINK_LABEL: Record<LinkType, string> = {
  ORDER_PLACED: "Order placed",
  ORDER_VALIDATED: "Order validated",
  ROBOT_ASSIGNED: "Robot assigned",
  PICKUP_CONFIRMED: "Handed to the robot",
  DELIVERY_CONFIRMED: "Received from the robot",
  MISSION_ABORTED: "Mission aborted",
};

type Verdict = "valid" | "broken" | "unchecked";

function verdictOf(link: CustodyLink, { valid, brokenAtSeq }: Verification): Verdict {
  if (valid || brokenAtSeq === undefined || link.seq < brokenAtSeq) return "valid";
  return link.seq === brokenAtSeq ? "broken" : "unchecked";
}

export function AuditRecord({ orderId }: { orderId: string }) {
  const chain = useCustodyChain(orderId);
  const verification = useVerification(orderId);
  const error = chain.error ?? verification.error;

  return (
    <>
      <PageHeader icon={<ChainIcon />} title={shortId(orderId)} parent={{ label: "Custody audit", href: "/app/audit" }}>
        <CopyButton value={orderId} label="Copy order ID" />
      </PageHeader>
      <Scroll>
        {chain.data && verification.data ? (
          <Record orderId={orderId} links={chain.data} report={verification.data} />
        ) : isUnknownId(error) ? (
          <EmptyState icon={<ChainIcon />} title="No custody record">
            <p>Nothing was signed for {shortId(orderId)}. Check that the ID is complete.</p>
            <TextLink href="/app/audit" className="mt-3 inline-block">
              Try another ID
            </TextLink>
          </EmptyState>
        ) : error ? (
          <LoadError error={error} retry={() => void Promise.all([chain.refetch(), verification.refetch()])} />
        ) : (
          <SkeletonRows />
        )}
      </Scroll>
    </>
  );
}

function Record({ orderId, links, report }: { orderId: string; links: CustodyLink[]; report: Verification }) {
  return (
    <div className="mx-auto max-w-[720px] px-6 py-10 max-sm:px-4 max-sm:py-6">
      <div className="flex items-start gap-4">
        <motion.span
          initial={{ scale: 0.7, opacity: 0 }}
          animate={{ scale: 1, opacity: 1 }}
          transition={{ type: "spring", bounce: 0.35, duration: 0.5, delay: links.length * 0.09 }}
          className={clsx(
            "grid size-10 shrink-0 place-items-center rounded-xl [&_svg]:size-5",
            report.valid ? "bg-green/15 text-green" : "bg-red/15 text-red",
          )}
        >
          {report.valid ? <ShieldIcon /> : <AlertIcon />}
        </motion.span>
        <div>
          <h2 className="text-display tracking-[-0.022em]">{report.valid ? "Record verified" : "Record was changed"}</h2>
          <p className="mt-1 text-body text-fg-3">
            {report.valid
              ? `All ${report.links} signatures match and every link follows the one before it.`
              : `Entry ${report.brokenAtSeq} fails the check. Don't trust it or anything after it.`}
          </p>
          {parseOrderId(orderId) && (
            <TextLink href={`/app/orders/${orderId}`} className="mt-2 inline-block">
              Open the order
            </TextLink>
          )}
        </div>
      </div>
      <ol className="mt-10">
        {links.map((link, i) => (
          <Entry
            key={link.seq}
            link={link}
            verdict={verdictOf(link, report)}
            reason={report.reason}
            last={i === links.length - 1}
            delay={i * 0.09}
          />
        ))}
      </ol>
    </div>
  );
}

const MARK: Record<Verdict, { className: string; label: string }> = {
  valid: { className: "bg-green text-panel", label: "Verified" },
  broken: { className: "bg-red text-panel", label: "Fails the check" },
  unchecked: { className: "border border-line-strong bg-panel text-fg-3", label: "Not checked" },
};

function Entry({ link, verdict, reason, last, delay }: {
  link: CustodyLink;
  verdict: Verdict;
  reason: string | undefined;
  last: boolean;
  delay: number;
}) {
  const person = usePersonName();
  const [open, setOpen] = useState(verdict === "broken");
  const mark = MARK[verdict];
  const who = [link.actorId && person(link.actorId), link.robotId].filter(Boolean).join(", ");

  return (
    <li className="relative flex gap-4 pb-3">
      {!last && (
        <motion.span
          aria-hidden="true"
          initial={{ scaleY: 0 }}
          animate={{ scaleY: 1 }}
          transition={{ delay: delay + 0.08, duration: 0.2 }}
          className={clsx("absolute top-9 bottom-[-9px] left-[9.5px] w-px origin-top", verdict === "valid" ? "bg-green/50" : "bg-line-strong")}
        />
      )}
      <motion.span
        role="img"
        aria-label={mark.label}
        initial={{ scale: 0 }}
        animate={{ scale: 1 }}
        transition={{ type: "spring", bounce: 0.4, duration: 0.4, delay }}
        className={clsx("z-[1] mt-3 grid size-5 shrink-0 place-items-center rounded-full [&_svg]:size-3 [&_svg]:stroke-2", mark.className)}
      >
        {verdict === "valid" ? <CheckIcon /> : verdict === "broken" ? <CloseIcon /> : null}
      </motion.span>
      <div className={clsx("min-w-0 flex-1 rounded-xl border", verdict === "broken" ? "border-red/40" : "border-line", verdict === "unchecked" && "opacity-60")}>
        <button
          type="button"
          data-row
          aria-expanded={open}
          onClick={() => setOpen(!open)}
          className="flex min-h-11 w-full flex-wrap items-center gap-x-3 gap-y-0.5 rounded-xl px-4 py-2.5 text-left transition-colors duration-100 hover:bg-hover"
        >
          <span className="font-medium text-fg">{LINK_LABEL[link.type]}</span>
          <span className="text-fg-3">{who}</span>
          <time dateTime={link.ts} className="tabular ml-auto text-mini text-fg-3">
            {formatExactTime(link.ts)}
          </time>
          <ChevronRightIcon className={clsx("size-3.5 text-fg-3 transition-transform duration-150", open && "rotate-90")} />
        </button>
        <AnimatePresence initial={false}>
          {open && (
            <motion.div initial={{ height: 0, opacity: 0 }} animate={{ height: "auto", opacity: 1 }} exit={{ height: 0, opacity: 0 }} className="overflow-hidden">
              <div className="border-t border-line px-4 py-3">
                {verdict === "broken" && reason && <p className="mb-2 text-red">{reason}</p>}
                {verdict === "unchecked" && <p className="mb-2 text-fg-3">Not checked, because an earlier entry fails.</p>}
                <Proof label="Event" value={link.payloadHash} />
                <Proof label="Previous" value={link.prevHash} />
                <Proof label="Signature" value={link.signature} />
              </div>
            </motion.div>
          )}
        </AnimatePresence>
      </div>
    </li>
  );
}

function Proof({ label, value }: { label: string; value: string }) {
  return (
    <p className="flex items-center gap-3">
      <span className="w-16 shrink-0 text-mini text-fg-3">{label}</span>
      <span className="min-w-0 flex-1 truncate font-mono text-mini text-fg-2">{value}</span>
      <CopyButton value={value} label={`Copy ${label.toLowerCase()}`} />
    </p>
  );
}

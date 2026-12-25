"use client";

import { Command } from "cmdk";
import { useRouter } from "next/navigation";
import { useState } from "react";

import { ArrowRightIcon, LogOutIcon, PlusIcon } from "@/components/icons";
import { Dialog, Keys } from "@/components/ui/overlay";
import { ORDER_READERS, sectionsFor } from "@/lib/access";
import { shortId } from "@/lib/format";
import { parseOrderId } from "@/lib/orders";
import { matchText } from "@/lib/search";
import { useShell } from "./context";
import { SECTION_ICON } from "./section-icon";
import { logOut } from "./session-dialog";

const ITEM =
  "flex h-10 cursor-pointer items-center gap-3 rounded-lg px-3 text-ui text-fg-2 select-none data-[selected=true]:bg-active data-[selected=true]:text-fg [&_svg]:text-fg-3";
const GROUP = "[&_[cmdk-group-heading]]:px-3 [&_[cmdk-group-heading]]:py-2 [&_[cmdk-group-heading]]:text-mini [&_[cmdk-group-heading]]:text-fg-3";

export function CommandMenu({ open, onOpenChange }: { open: boolean; onOpenChange: (open: boolean) => void }) {
  return (
    <Dialog open={open} onOpenChange={onOpenChange} bare title="Search and commands" className="max-w-[600px] overflow-hidden">
      <Commands close={() => onOpenChange(false)} />
    </Dialog>
  );
}

function Commands({ close }: { close: () => void }) {
  const router = useRouter();
  const { me, compose } = useShell();
  const [search, setSearch] = useState("");
  const id = parseOrderId(search);

  const run = (action: () => void) => () => {
    close();
    action();
  };

  return (
    <Command label="Commands" loop filter={matchText}>
      <Command.Input
        value={search}
        onValueChange={setSearch}
        autoFocus
        placeholder="Type a command or paste an order ID"
        className="h-13 w-full border-b border-line bg-transparent px-5 text-body text-fg outline-none placeholder:text-fg-3"
      />
      <Command.List className="max-h-[340px] overflow-y-auto p-1.5">
        <Command.Empty className="px-3 py-8 text-center text-fg-3">No matching command</Command.Empty>
        {id && (
          <Command.Group heading="Order" className={GROUP}>
            {me.roles.some((role) => ORDER_READERS.includes(role)) && (
              <Command.Item value={id} onSelect={run(() => router.push(`/app/orders/${id}`))} className={ITEM}>
                <ArrowRightIcon /> Open order {shortId(id)}
              </Command.Item>
            )}
            {me.roles.includes("AUDITOR") && (
              <Command.Item value={`${id} audit`} onSelect={run(() => router.push(`/app/audit/${id}`))} className={ITEM}>
                <ArrowRightIcon /> Verify custody of {shortId(id)}
              </Command.Item>
            )}
          </Command.Group>
        )}
        {compose && (
          <Command.Group heading="Orders" className={GROUP}>
            <Command.Item onSelect={run(() => compose())} className={ITEM}>
              <PlusIcon /> New order
              <span className="ml-auto">
                <Keys keys={["C"]} />
              </span>
            </Command.Item>
          </Command.Group>
        )}
        <Command.Group heading="Go to" className={GROUP}>
          {sectionsFor(me.roles).map((section) => {
            const Icon = SECTION_ICON[section.id];
            return (
              <Command.Item key={section.id} onSelect={run(() => router.push(section.href))} className={ITEM}>
                <Icon /> {section.label}
                <span className="ml-auto">
                  <Keys keys={["G", section.key.toUpperCase()]} />
                </span>
              </Command.Item>
            );
          })}
        </Command.Group>
        <Command.Group heading="Account" className={GROUP}>
          <Command.Item onSelect={run(logOut)} className={ITEM}>
            <LogOutIcon /> Log out
          </Command.Item>
        </Command.Group>
      </Command.List>
    </Command>
  );
}

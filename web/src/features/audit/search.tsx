"use client";

import { useRouter } from "next/navigation";
import { useState, type FormEvent } from "react";

import { ChainIcon, KeyIcon, SearchIcon } from "@/components/icons";
import { PageHeader, Scroll } from "@/components/shell/page";
import { CopyButton } from "@/components/ui/bits";
import { Button } from "@/components/ui/button";
import { parseOrderId } from "@/lib/orders";
import { usePublicKey } from "@/lib/queries";

export function AuditSearch() {
  const router = useRouter();
  const [orderId, setOrderId] = useState("");
  const { data: key } = usePublicKey();

  function submit(event: FormEvent) {
    event.preventDefault();
    router.push(`/app/audit/${encodeURIComponent(parseOrderId(orderId) ?? orderId.trim())}`);
  }

  return (
    <>
      <PageHeader icon={<ChainIcon />} title="Custody audit" />
      <Scroll>
        <div className="mx-auto max-w-[520px] px-6 pt-[16vh] pb-16">
          <h2 className="text-display tracking-[-0.022em]">Verify an order</h2>
          <p className="mt-2 text-body text-fg-3">
            Every handover is signed and linked to the one before it. Enter an order ID to check that nothing was changed.
          </p>
          <form
            onSubmit={submit}
            className="mt-6 flex h-11 items-center gap-2 rounded-full border border-line-strong bg-white/[0.03] pr-1.5 pl-4 transition-colors duration-150 focus-within:border-accent"
          >
            <SearchIcon className="text-fg-3" />
            <input
              autoFocus
              aria-label="Order ID"
              placeholder="Order ID, e.g. ORD-DEMO-1"
              value={orderId}
              spellCheck={false}
              onChange={(event) => setOrderId(event.target.value)}
              className="min-w-0 flex-1 bg-transparent text-ui text-fg outline-none placeholder:text-fg-3"
            />
            <Button type="submit" variant="primary" disabled={!orderId.trim()}>
              Verify
            </Button>
          </form>
          {key && (
            <div className="mt-14 border-t border-line pt-5">
              <p className="flex items-center gap-2 font-medium text-fg-2">
                <KeyIcon className="text-fg-3" /> {key.algorithm} public key
              </p>
              <p className="mt-1 text-fg-3">Use it to check signatures yourself, outside DoseRunner.</p>
              <p className="mt-3 flex items-center gap-2 rounded-lg bg-raised py-1.5 pr-1.5 pl-3 font-mono text-mini text-fg-2">
                <span className="min-w-0 flex-1 truncate">{key.publicKey}</span>
                <CopyButton value={key.publicKey} label="Copy public key" />
              </p>
            </div>
          )}
        </div>
      </Scroll>
    </>
  );
}

"use client";

import { clsx } from "clsx";
import { Command } from "cmdk";
import { useRouter } from "next/navigation";
import { useState, type FormEvent } from "react";
import { toast } from "sonner";

import { CloseIcon, PillIcon, WardIcon } from "@/components/icons";
import { ControlledTag, DrugName, LoadError } from "@/components/ui/bits";
import { Button, IconButton } from "@/components/ui/button";
import { Dialog, DialogFooter, SendKeys } from "@/components/ui/overlay";
import { Picker } from "@/components/ui/picker";
import { isUnanswered } from "@/lib/api";
import type { Drug } from "@/lib/contract";
import { formLabel } from "@/lib/format";
import { WARD_OPTIONS, wardName } from "@/lib/hospital";
import { maxQty, toRequest, type OrderDraft } from "@/lib/orders";
import { useFormulary, usePlaceOrder } from "@/lib/queries";
import { matchText } from "@/lib/search";

const EMPTY: OrderDraft = { drug: undefined, patientRef: "", qty: 1, ward: "", room: "" };

interface ComposerProps {
  open: boolean;
  /** Preselects a ward, for example the one the list is filtered on. */
  ward?: string;
  onOpenChange: (open: boolean) => void;
}

/** Places an order the way Linear creates an issue. A draft survives closing the dialog. */
export function OrderComposer({ open, ward, onOpenChange }: ComposerProps) {
  const router = useRouter();
  const placeOrder = usePlaceOrder();
  const [draft, setDraft] = useState(EMPTY);
  // A placed order stays readable while the dialog fades out, and makes way at the next opening.
  const [placed, setPlaced] = useState(false);
  if (open && placed) {
    setPlaced(false);
    setDraft(EMPTY);
  }
  const change = (part: Partial<OrderDraft>) => setDraft((old) => ({ ...old, ...part }));

  const current = { ...draft, ward: draft.ward || ward || "" };
  const checked = toRequest(current);
  const unsure = "request" in checked && isUnanswered(placeOrder.error);

  function submit(event: FormEvent) {
    event.preventDefault();
    if (!("request" in checked)) return;
    placeOrder.mutate(checked.request, {
      onSuccess: (order) => {
        setPlaced(true);
        onOpenChange(false);
        toast.success("Order sent to the pharmacy", {
          action: { label: "Open", onClick: () => router.push(`/app/orders/${order.id}`) },
        });
      },
    });
  }

  return (
    <Dialog open={open} onOpenChange={onOpenChange} bare title="New order" className="max-w-[600px]">
      <form onSubmit={submit}>
        <div className="flex items-center gap-2 px-4 pt-3.5 text-mini font-medium text-fg-2">
          <PillIcon className="text-fg-3" /> New order
          <IconButton label="Close" className="ml-auto" onClick={() => onOpenChange(false)}>
            <CloseIcon />
          </IconButton>
        </div>

        {current.drug ? (
          <Details drug={current.drug} draft={current} change={change} />
        ) : (
          <DrugSearch onPick={(drug) => change({ drug, qty: Math.min(draft.qty, maxQty(drug)) })} />
        )}

        <DialogFooter>
          <p className={clsx("mr-auto text-mini", unsure ? "text-orange" : "text-fg-3")} aria-live="polite">
            {"problem" in checked
              ? checked.problem
              : unsure
                ? "No answer came back. Check your orders before you place it again."
                : `To ${wardName(checked.request.ward)}`}
          </p>
          <Button type="submit" variant="primary" busy={placeOrder.isPending} disabled={"problem" in checked}>
            Place order
            <SendKeys />
          </Button>
        </DialogFooter>
      </form>
    </Dialog>
  );
}

function DrugSearch({ onPick }: { onPick: (drug: Drug) => void }) {
  const { data: drugs, error, refetch } = useFormulary();
  if (error) return <LoadError error={error} retry={() => void refetch()} />;
  return (
    <Command label="Medication" loop filter={matchText} className="pt-2">
      <Command.Input
        autoFocus
        placeholder="Which medication?"
        className="h-10 w-full bg-transparent px-5 text-title font-medium text-fg outline-none placeholder:text-fg-4"
      />
      <Command.List className="mt-1 h-[264px] overflow-y-auto px-2 pb-2">
        <Command.Empty className="px-3 py-10 text-center text-fg-3">
          {drugs ? "Not in the formulary" : "Loading the formulary"}
        </Command.Empty>
        {drugs?.map((drug) => (
          <Command.Item
            key={drug.code}
            value={`${drug.name} ${drug.code}`}
            onSelect={() => onPick(drug)}
            className="flex min-h-10 cursor-pointer items-center gap-3 rounded-lg px-3 py-1.5 text-fg-2 select-none data-[selected=true]:bg-active data-[selected=true]:text-fg"
          >
            <span className="min-w-0 flex-1">
              <DrugName>{drug.name}</DrugName>
            </span>
            {drug.controlled && <ControlledTag compact />}
            <span className="w-16 text-right text-mini text-fg-3">{formLabel(drug.form)}</span>
          </Command.Item>
        ))}
      </Command.List>
    </Command>
  );
}

const PILL =
  "h-8 rounded-full border border-line bg-control px-3 text-mini pointer-coarse:text-[16px] font-medium text-fg-2 transition-colors duration-100 hover:bg-control-hover focus-visible:border-accent focus-visible:outline-none";

function Details({ drug, draft, change }: {
  drug: Drug;
  draft: OrderDraft;
  change: (part: Partial<OrderDraft>) => void;
}) {
  const limit = maxQty(drug);
  return (
    <div className="animate-fade-in px-5 pt-3 pb-5">
      <div className="flex items-center gap-2">
        <p className="min-w-0 text-title font-medium text-fg">
          <DrugName>{drug.name}</DrugName>
        </p>
        {drug.controlled && <ControlledTag compact />}
        <Button variant="ghost" size="sm" onClick={() => change({ drug: undefined })}>
          Change
        </Button>
      </div>
      <input
        autoFocus
        aria-label="Patient reference"
        placeholder="Patient reference, e.g. P-0042"
        value={draft.patientRef}
        maxLength={64}
        onChange={(event) => change({ patientRef: event.target.value })}
        className="mt-1 h-9 w-full bg-transparent text-body text-fg outline-none placeholder:text-fg-3"
      />
      <div className="mt-20 flex flex-wrap items-center gap-2 max-sm:mt-10">
        <div className="flex h-8 items-center rounded-full border border-line bg-control px-1 text-mini font-medium text-fg-2">
          <IconButton label="One less" className="size-6" disabled={draft.qty <= 1} onClick={() => change({ qty: draft.qty - 1 })}>
            −
          </IconButton>
          <input
            aria-label="Quantity"
            inputMode="numeric"
            value={Number.isNaN(draft.qty) ? "" : draft.qty}
            onChange={(event) => change({ qty: Number.parseInt(event.target.value, 10) })}
            className="tabular w-8 bg-transparent text-center text-fg outline-none"
          />
          <IconButton
            label="One more"
            className="size-6"
            disabled={draft.qty >= limit}
            onClick={() => change({ qty: (draft.qty || 0) + 1 })}
          >
            +
          </IconButton>
        </div>
        <Picker options={WARD_OPTIONS} value={draft.ward || null} onChange={(ward) => change({ ward: ward ?? "" })} placeholder="Deliver to">
          <button type="button" className={`${PILL} inline-flex items-center gap-1.5`}>
            <WardIcon className="size-3.5 text-fg-3" />
            {draft.ward ? wardName(draft.ward) : "Ward"}
          </button>
        </Picker>
        <input
          aria-label="Room"
          placeholder="Room"
          value={draft.room}
          maxLength={16}
          onChange={(event) => change({ room: event.target.value })}
          className={`${PILL} w-20 text-center placeholder:text-fg-2`}
        />
      </div>
    </div>
  );
}

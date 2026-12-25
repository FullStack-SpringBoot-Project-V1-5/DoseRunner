"use client";

import { clsx } from "clsx";
import { useState, type FormEvent } from "react";
import { toast } from "sonner";

import { EditIcon, PillIcon, SearchIcon } from "@/components/icons";
import { PageHeader, Scroll, Toolbar } from "@/components/shell/page";
import { Chip, ControlledTag, DrugName, EmptyState, Field, Input, LoadError, SkeletonRows, Switch, Tabs } from "@/components/ui/bits";
import { Button } from "@/components/ui/button";
import { Dialog, DialogFooter, useDialogFor } from "@/components/ui/overlay";
import type { Drug, Stock } from "@/lib/contract";
import { formLabel } from "@/lib/format";
import { useFormulary, useStock, useUpdateDrug } from "@/lib/queries";

type View = "all" | "controlled";

export function Formulary() {
  const { data: drugs, error, refetch } = useFormulary();
  const { data: stock } = useStock();
  const [view, setView] = useState<View>("all");
  const [search, setSearch] = useState("");
  const editing = useDialogFor<Drug>();

  const wanted = search.trim().toLowerCase();
  const shown = drugs?.filter(
    (drug) =>
      (view === "all" || drug.controlled) && (drug.name.toLowerCase().includes(wanted) || drug.code.toLowerCase().includes(wanted)),
  );
  const stockOf = new Map(stock?.map((item) => [item.drugCode, item]));

  return (
    <>
      <PageHeader icon={<PillIcon />} title="Formulary" />
      <Toolbar>
        <Tabs
          label="Drugs"
          value={view}
          onChange={setView}
          tabs={[
            { id: "all", label: "All", count: drugs?.length },
            { id: "controlled", label: "Controlled", count: drugs?.filter((drug) => drug.controlled).length },
          ]}
        />
        <label className="ml-auto flex h-7 w-52 shrink-0 items-center gap-2 rounded-full border border-line px-2.5 text-fg-3 transition-colors duration-100 focus-within:border-accent max-sm:w-36">
          <SearchIcon className="size-3.5" />
          <input
            type="search"
            aria-label="Find a drug"
            placeholder="Find a drug"
            value={search}
            onChange={(event) => setSearch(event.target.value)}
            className="w-full bg-transparent text-mini text-fg outline-none placeholder:text-fg-3"
          />
        </label>
      </Toolbar>
      <Scroll>
        {!shown ? (
          error ? <LoadError error={error} retry={() => void refetch()} /> : <SkeletonRows rows={10} />
        ) : shown.length === 0 ? (
          <EmptyState icon={<PillIcon />} title="No drug matches" />
        ) : (
          <table className="w-full text-left">
            <thead className="sticky top-0 z-10 bg-panel text-mini text-fg-3">
              <tr className="border-b border-line [&>th]:h-9 [&>th]:font-medium">
                <th className="pl-5">Drug</th>
                <th className="w-28 max-md:hidden">Code</th>
                <th className="w-28 max-sm:hidden">Form</th>
                <th className="w-24 pr-3 text-right">Available</th>
                <th className="w-24 pr-3 text-right max-sm:hidden">Reserved</th>
                <th className="w-12">
                  <span className="sr-only">Edit</span>
                </th>
              </tr>
            </thead>
            <tbody>
              {shown.map((drug) => (
                <Row key={drug.code} drug={drug} stock={stockOf.get(drug.code)} edit={() => editing.show(drug)} />
              ))}
            </tbody>
          </table>
        )}
      </Scroll>
      {editing.subject && <EditDrug key={editing.opening} {...editing.props} drug={editing.subject} />}
    </>
  );
}

function Row({ drug, stock, edit }: { drug: Drug; stock: Stock | undefined; edit: () => void }) {
  return (
    <tr className="group h-11 transition-colors duration-100 hover:bg-hover">
      <td className="py-1.5 pl-5">
        <span className="flex items-center gap-2.5">
          <span className="font-medium text-fg">
            <DrugName>{drug.name}</DrugName>
          </span>
          {drug.controlled && <ControlledTag compact />}
        </span>
      </td>
      <td className="font-mono text-mini text-fg-3 max-md:hidden">{drug.code}</td>
      <td className="max-sm:hidden">
        <Chip>{formLabel(drug.form)}</Chip>
      </td>
      <td className={clsx("tabular pr-3 text-right", stock?.available === 0 ? "text-red" : "text-fg")}>
        {stock?.available === 0 ? "Out" : stock?.available}
      </td>
      <td className="tabular pr-3 text-right text-fg-3 max-sm:hidden">{stock?.reserved || ""}</td>
      <td className="pr-3 text-right">
        <button
          type="button"
          data-row
          aria-label={`Edit ${drug.name}`}
          onClick={edit}
          className="inline-flex size-7 items-center justify-center rounded-full text-fg-3 opacity-0 transition-opacity duration-100 group-hover:opacity-100 hover:bg-active hover:text-fg focus-visible:opacity-100 pointer-coarse:opacity-100"
        >
          <EditIcon />
        </button>
      </td>
    </tr>
  );
}

function EditDrug({ drug, open, onOpenChange }: { drug: Drug; open: boolean; onOpenChange: (open: boolean) => void }) {
  const update = useUpdateDrug();
  const [draft, setDraft] = useState(drug);

  function submit(event: FormEvent) {
    event.preventDefault();
    update.mutate(
      { ...draft, name: draft.name.trim(), form: draft.form.trim().toUpperCase() },
      {
        onSuccess: () => {
          onOpenChange(false);
          toast.success(`${drug.code} updated`);
        },
      },
    );
  }

  return (
    <Dialog open={open} onOpenChange={onOpenChange} title="Edit drug" description={drug.code}>
      <form onSubmit={submit}>
        <div className="space-y-4 px-5 py-4">
          <Field label="Name">
            <Input autoFocus required maxLength={128} value={draft.name} onChange={(e) => setDraft({ ...draft, name: e.target.value })} />
          </Field>
          <Field label="Form" hint="For example tablet, capsule or injection">
            <Input
              required
              maxLength={32}
              value={formLabel(draft.form)}
              onChange={(e) => setDraft({ ...draft, form: e.target.value })}
            />
          </Field>
          <div className="flex items-center gap-4">
            <div className="flex-1">
              <p className="text-mini font-medium text-fg-2">Controlled substance</p>
              <p className="text-mini text-fg-3">New orders are limited to 10 units.</p>
            </div>
            <Switch label="Controlled substance" checked={draft.controlled} onChange={(controlled) => setDraft({ ...draft, controlled })} />
          </div>
        </div>
        <DialogFooter>
          <Button variant="ghost" onClick={() => onOpenChange(false)}>
            Cancel
          </Button>
          <Button type="submit" variant="primary" busy={update.isPending} disabled={!draft.name.trim() || !draft.form.trim()}>
            Save changes
          </Button>
        </DialogFooter>
      </form>
    </Dialog>
  );
}

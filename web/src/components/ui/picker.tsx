"use client";

import { Command } from "cmdk";
import { useState, type ReactNode } from "react";

import { CheckIcon } from "@/components/icons";
import { matchText } from "@/lib/search";
import { PopoverContent, PopoverRoot, PopoverTrigger } from "./overlay";

export interface Option {
  value: string;
  label: string;
  detail?: string;
}

/** Click, type two letters, press Enter: the way Linear sets a property. */
export function Picker({ options, value, onChange, placeholder, clearLabel, children }: {
  options: readonly Option[];
  value: string | null;
  onChange: (value: string | null) => void;
  placeholder: string;
  /** Adds a first entry that clears the choice. */
  clearLabel?: string;
  children: ReactNode;
}) {
  const [open, setOpen] = useState(false);
  const choose = (next: string | null) => () => {
    onChange(next);
    setOpen(false);
  };
  const item =
    "flex h-8 cursor-pointer items-center gap-2.5 rounded-lg px-2.5 text-ui text-fg-2 select-none data-[selected=true]:bg-active data-[selected=true]:text-fg";
  return (
    <PopoverRoot open={open} onOpenChange={setOpen}>
      <PopoverTrigger asChild>{children}</PopoverTrigger>
      <PopoverContent className="w-[260px] overflow-hidden">
        <Command loop filter={matchText}>
          <Command.Input
            autoFocus
            placeholder={placeholder}
            className="h-10 w-full border-b border-line bg-transparent px-3.5 text-ui text-fg outline-none placeholder:text-fg-3"
          />
          <Command.List className="max-h-[280px] overflow-y-auto p-1">
            <Command.Empty className="px-3 py-6 text-center text-fg-3">Nothing found</Command.Empty>
            {clearLabel && (
              <Command.Item value={clearLabel} onSelect={choose(null)} className={item}>
                <span className="flex-1">{clearLabel}</span>
                {value === null && <CheckIcon />}
              </Command.Item>
            )}
            {options.map((option) => (
              <Command.Item
                key={option.value}
                value={`${option.label} ${option.detail ?? ""} ${option.value}`}
                onSelect={choose(option.value)}
                className={item}
              >
                <span className="min-w-0 flex-1 truncate">{option.label}</span>
                {option.detail && <span className="text-mini text-fg-3">{option.detail}</span>}
                {option.value === value && <CheckIcon />}
              </Command.Item>
            ))}
          </Command.List>
        </Command>
      </PopoverContent>
    </PopoverRoot>
  );
}

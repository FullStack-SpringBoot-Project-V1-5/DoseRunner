"use client";

import { useRouter } from "next/navigation";
import { useEffect, useRef } from "react";

import { sectionsFor } from "@/lib/access";
import type { Role } from "@/lib/contract";

/** True when a single letter should reach the app and not a field, a dialog or an open menu. */
function isFree(event: KeyboardEvent): boolean {
  if (event.metaKey || event.ctrlKey || event.altKey || event.defaultPrevented) return false;
  const { target } = event;
  if (target instanceof Element && target.closest("input, textarea, select, [contenteditable]")) return false;
  return !document.querySelector("[role=dialog], [role=menu]");
}

let last = { page: "", index: 0 };

/**
 * Moves focus through the rows of the page, as J and K do in Linear.
 * When the focused row has left the list, J lands on the row that took its place.
 */
function moveFocus(step: 1 | -1) {
  const rows = [...document.querySelectorAll<HTMLElement>("[data-row]")];
  if (rows.length === 0) return;
  const page = window.location.pathname;
  let from = rows.indexOf(document.activeElement as HTMLElement);
  if (from < 0) {
    if (last.page === page) from = step === 1 ? last.index - 1 : last.index;
    else from = step === 1 ? -1 : rows.length;
  }
  const index = Math.min(rows.length - 1, Math.max(0, from + step));
  last = { page, index };
  rows[index]!.focus();
  rows[index]!.scrollIntoView({ block: "nearest" });
}

interface Options {
  roles: readonly Role[];
  compose: (() => void) | null;
  toggleCommands: () => void;
}

export function useShortcuts(options: Options) {
  const router = useRouter();
  const latest = useRef(options);
  useEffect(() => {
    latest.current = options;
  });

  useEffect(() => {
    let goPressedAt = 0;
    function onKeyDown(event: KeyboardEvent) {
      if (!event.key) return; // Chrome's autofill sends key events without one.
      const { roles, compose, toggleCommands } = latest.current;
      const key = event.key.toLowerCase();
      if ((event.metaKey || event.ctrlKey) && key === "k") {
        event.preventDefault();
        toggleCommands();
        return;
      }
      if (!isFree(event)) return;

      if (event.timeStamp - goPressedAt < 1_000) {
        goPressedAt = 0;
        const section = sectionsFor(roles).find((s) => s.key === key);
        if (section) {
          event.preventDefault();
          router.push(section.href);
          return;
        }
      }
      if (key === "g") goPressedAt = event.timeStamp;
      else if (key === "c" && compose) {
        event.preventDefault();
        compose();
      } else if (key === "j" || key === "arrowdown" || key === "k" || key === "arrowup") {
        event.preventDefault();
        moveFocus(key === "j" || key === "arrowdown" ? 1 : -1);
      }
    }
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, [router]);
}

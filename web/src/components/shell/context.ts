"use client";

import { createContext, useContext } from "react";

import type { Me, Role } from "@/lib/contract";

interface ShellContext {
  me: Me;
  openMenu: () => void;
  /** Opens the new-order composer; null for people who cannot place orders. */
  compose: ((ward?: string) => void) | null;
}

export const ShellContext = createContext<ShellContext | null>(null);

export function useShell(): ShellContext {
  const shell = useContext(ShellContext);
  if (!shell) throw new Error("useShell needs <Shell>");
  return shell;
}

export function useHasRole(role: Role): boolean {
  return useShell().me.roles.includes(role);
}

/** How to name the person behind a user id. The services only give ids to non-admins. */
export function usePersonName(): (id: string) => string {
  const { me } = useShell();
  return (id) => (id === me.id ? "You" : id === "dispatch-service" ? "Dispatch" : id.includes("-") && id.length > 20 ? `User ${id.slice(-4)}` : id);
}

import { useSyncExternalStore } from "react";

/**
 * Tokens last 15 minutes and cannot be refreshed. When one runs out the page stays as it is and asks for the password
 * again, so nobody loses a half-written order.
 */
let ended = false;
const listeners = new Set<() => void>();

function set(value: boolean) {
  if (ended === value) return;
  ended = value;
  listeners.forEach((notify) => notify());
}

export const endSession = () => set(true);
export const resumeSession = () => set(false);

function subscribe(listener: () => void) {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

export function useSessionEnded(): boolean {
  return useSyncExternalStore(subscribe, () => ended, () => false);
}

/** A polling interval that pauses while the session has ended. */
export function every(ms: number): () => number | false {
  return () => (ended ? false : ms);
}

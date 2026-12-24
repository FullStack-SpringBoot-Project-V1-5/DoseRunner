"use client";

import { useCallback } from "react";

import { NotResponding } from "@/components/shell/not-responding";
import { api } from "@/lib/api";

/**
 * Shown inside the shell. A retry loads the shell again too, and a failed one would take the sidebar and a half-written
 * order with it, so this waits until the services answer.
 */
export default function PageError({ retry }: { retry: () => void }) {
  const retryWhenUp = useCallback(
    () =>
      void api.get("/auth/me").then(
        () => retry(),
        () => undefined,
      ),
    [retry],
  );
  return <NotResponding retry={retryWhenUp} />;
}

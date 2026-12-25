"use client";

import { NotResponding } from "@/components/shell/not-responding";

export default function RootError({ retry }: { retry: () => void }) {
  return (
    <main className="flex min-h-dvh">
      <NotResponding retry={retry} />
    </main>
  );
}

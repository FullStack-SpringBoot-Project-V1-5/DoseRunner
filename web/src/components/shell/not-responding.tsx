"use client";

import { useEffect } from "react";

import { Logo } from "@/components/icons";
import { Button } from "@/components/ui/button";

/** For a page that could not load at all. It keeps trying, so it goes away by itself once the services are back. */
export function NotResponding({ retry }: { retry: () => void }) {
  useEffect(() => {
    const timer = setInterval(retry, 5_000);
    return () => clearInterval(timer);
  }, [retry]);

  return (
    <div role="alert" className="grid flex-1 place-items-center px-6 text-center">
      <div>
        <span className="inline-block text-fg-3">
          <Logo size={32} />
        </span>
        <h1 className="mt-6 text-title">This page didn&apos;t load</h1>
        <p className="mt-1 text-fg-3">The services may be restarting. It comes back by itself when they do.</p>
        <Button className="mt-5" onClick={retry}>
          Try again
        </Button>
      </div>
    </div>
  );
}

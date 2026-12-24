"use client";

import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { MotionConfig } from "motion/react";
import { usePathname } from "next/navigation";
import { useMemo, useState, type ReactNode } from "react";
import { Toaster } from "sonner";

import { Drawer, TooltipProvider } from "@/components/ui/overlay";
import { OrderComposer } from "@/features/orders/composer";
import { ApiError } from "@/lib/api";
import type { Me } from "@/lib/contract";
import { CommandMenu } from "./command-menu";
import { ShellContext } from "./context";
import { SessionDialog } from "./session-dialog";
import { useShortcuts } from "./shortcuts";
import { Sidebar } from "./sidebar";

function createClient() {
  return new QueryClient({
    defaultOptions: {
      queries: {
        staleTime: 1_000,
        retry: (failures, error) => failures < 2 && !(error instanceof ApiError && error.status >= 400 && error.status < 500),
      },
      // Offline, a write fails at once. By default it would wait and go out later, when the order may have moved on.
      mutations: { networkMode: "always" },
    },
  });
}

export function Shell({ me, demo, children }: { me: Me; demo: boolean; children: ReactNode }) {
  const [client] = useState(createClient);
  const [composer, setComposer] = useState<{ open: boolean; ward?: string }>({ open: false });
  const [commandOpen, setCommandOpen] = useState(false);
  const pathname = usePathname();
  const [menuOpenOn, setMenuOpenOn] = useState<string | null>(null);

  const canOrder = me.roles.includes("NURSE");
  const context = useMemo(
    () => ({
      me,
      openMenu: () => setMenuOpenOn(pathname),
      compose: canOrder ? (ward?: string) => setComposer({ open: true, ward }) : null,
    }),
    [me, canOrder, pathname],
  );
  useShortcuts({ roles: me.roles, compose: context.compose, toggleCommands: () => setCommandOpen((open) => !open) });

  const sidebar = <Sidebar demo={demo} openCommands={() => setCommandOpen(true)} />;

  return (
    <QueryClientProvider client={client}>
      <MotionConfig reducedMotion="user" transition={{ duration: 0.2, ease: [0.25, 0.46, 0.45, 0.94] }}>
        <TooltipProvider delayDuration={400} skipDelayDuration={200}>
          <ShellContext value={context}>
            <div className="flex h-dvh overflow-hidden">
              <aside className="hidden w-[232px] shrink-0 md:block">{sidebar}</aside>
              {/* Closes by itself after navigating: it is only open on the page it was opened on. */}
              <Drawer
                title="Navigation"
                open={menuOpenOn === pathname}
                onOpenChange={(open) => setMenuOpenOn(open ? pathname : null)}
              >
                {sidebar}
              </Drawer>
              <main className="flex min-w-0 flex-1 flex-col overflow-hidden bg-panel md:my-2 md:mr-2 md:rounded-xl md:border md:border-line">
                {children}
              </main>
            </div>
            {canOrder && (
              <OrderComposer
                open={composer.open}
                ward={composer.ward}
                onOpenChange={(open) => setComposer((current) => ({ ...current, open }))}
              />
            )}
            <CommandMenu open={commandOpen} onOpenChange={setCommandOpen} />
            <SessionDialog me={me} />
            <Toaster
              theme="dark"
              position="bottom-right"
              toastOptions={{
                classNames: {
                  toast: "!bg-overlay !border-line-strong !rounded-xl !text-ui !text-fg !font-sans !shadow-pop",
                  description: "!text-fg-3",
                  actionButton: "!bg-active !text-fg !rounded-full",
                },
              }}
            />
          </ShellContext>
        </TooltipProvider>
      </MotionConfig>
    </QueryClientProvider>
  );
}

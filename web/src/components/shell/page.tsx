"use client";

import Link from "next/link";
import { usePathname, useSearchParams } from "next/navigation";
import { useLayoutEffect, useRef, type ReactNode } from "react";

import { ChevronRightIcon, MenuIcon } from "@/components/icons";
import { IconButton } from "@/components/ui/button";
import { useOutOfDate } from "@/lib/queries";
import { useShell } from "./context";

interface PageHeaderProps {
  icon: ReactNode;
  title: string;
  /** The page this one sits under. */
  parent?: { label: string; href: string };
  children?: ReactNode;
}

export function PageHeader({ icon, title, parent, children }: PageHeaderProps) {
  const { openMenu } = useShell();
  const outOfDate = useOutOfDate();
  return (
    <header className="flex h-12 shrink-0 items-center gap-2 border-b border-line pr-3 pl-4">
      <IconButton label="Open navigation" onClick={openMenu} className="-ml-2 md:hidden">
        <MenuIcon />
      </IconButton>
      <span className="text-fg-3">{icon}</span>
      {parent && (
        <>
          <Link href={parent.href} className="font-medium text-fg-3 transition-colors duration-100 hover:text-fg">
            {parent.label}
          </Link>
          <ChevronRightIcon className="size-3.5 text-fg-4" />
        </>
      )}
      <h1 className="min-w-0 truncate text-ui font-medium">{title}</h1>
      <div className="ml-auto flex items-center gap-2">
        {outOfDate && (
          <span role="status" title="What you see may be out of date" className="flex items-center gap-2 px-1 text-mini whitespace-nowrap text-orange">
            <span className="size-1.5 animate-shimmer rounded-full bg-orange" /> Reconnecting
          </span>
        )}
        {children}
      </div>
    </header>
  );
}

export function Toolbar({ children }: { children: ReactNode }) {
  return <div className="flex h-12 shrink-0 items-center gap-2 overflow-x-auto px-3 [scrollbar-width:none]">{children}</div>;
}

const leftAt = new Map<string, number>();

/** Remembers how far each page was scrolled, for when people come back to it. */
export function Scroll({ children }: { children: ReactNode }) {
  const element = useRef<HTMLDivElement>(null);
  const page = `${usePathname()}?${useSearchParams()}`;
  useLayoutEffect(() => {
    element.current!.scrollTop = leftAt.get(page) ?? 0;
  }, [page]);
  return (
    <div
      ref={element}
      onScroll={(event) => leftAt.set(page, event.currentTarget.scrollTop)}
      className="min-h-0 flex-1 overflow-y-auto"
    >
      {children}
    </div>
  );
}

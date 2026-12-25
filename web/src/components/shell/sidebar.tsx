"use client";

import { clsx } from "clsx";
import Link from "next/link";
import { usePathname } from "next/navigation";

import { ChevronDownIcon, Logo, LogOutIcon, PlusIcon, SearchIcon } from "@/components/icons";
import { Avatar } from "@/components/ui/bits";
import { IconButton } from "@/components/ui/button";
import { Menu, MenuContent, MenuItem, MenuLabel, MenuTrigger, Tooltip } from "@/components/ui/overlay";
import { ROLE_LABEL, sectionsFor } from "@/lib/access";
import { useQueue } from "@/lib/queries";
import { useShell } from "./context";
import { SECTION_ICON } from "./section-icon";
import { logOut } from "./session-dialog";

export function Sidebar({ demo, openCommands }: { demo: boolean; openCommands: () => void }) {
  const { me, compose } = useShell();
  const pathname = usePathname();

  return (
    <div className="flex h-full flex-col px-3 pt-3 pb-3">
      <div className="flex h-9 items-center gap-1 pl-1.5">
        <span className="flex flex-1 items-center gap-2 font-semibold text-fg">
          <Logo size={18} />
          DoseRunner
        </span>
        <Tooltip label="Search" keys={["Ctrl", "K"]}>
          <IconButton label="Search" onClick={openCommands}>
            <SearchIcon />
          </IconButton>
        </Tooltip>
        {compose && (
          <Tooltip label="New order" keys={["C"]}>
            <IconButton label="New order" onClick={() => compose()} className="border border-line bg-control text-fg">
              <PlusIcon />
            </IconButton>
          </Tooltip>
        )}
      </div>

      <nav aria-label="Main" className="mt-4 flex-1 space-y-px">
        {sectionsFor(me.roles).map((section) => {
          const Icon = SECTION_ICON[section.id];
          const current = pathname.startsWith(section.href);
          return (
            <Link
              key={section.id}
              href={section.href}
              aria-current={current ? "page" : undefined}
              className={clsx(
                "flex h-8 items-center gap-2.5 rounded-lg px-2 font-medium transition-colors duration-100",
                current ? "bg-active text-fg" : "text-fg-3 hover:bg-hover hover:text-fg-2",
              )}
            >
              <Icon />
              {section.label}
              {section.id === "pharmacy" && <QueueCount />}
            </Link>
          );
        })}
      </nav>

      {demo && (
        <p className="mb-3 rounded-lg border border-line px-3 py-2 text-mini text-fg-3">
          <span className="font-medium text-fg-2">Demo hospital.</span> Made-up data that resets when the server restarts.
        </p>
      )}

      <Menu>
        <MenuTrigger className="flex h-9 items-center gap-2.5 rounded-lg px-2 text-left transition-colors duration-100 hover:bg-hover data-[state=open]:bg-active">
          <Avatar name={me.username} size={20} />
          <span className="min-w-0 flex-1 truncate font-medium text-fg-2">{me.username}</span>
          <ChevronDownIcon className="text-fg-3" />
        </MenuTrigger>
        <MenuContent side="top" align="start" className="w-[208px]">
          <MenuLabel>{me.roles.map((role) => ROLE_LABEL[role]).join(", ") || "No role yet"}</MenuLabel>
          <MenuItem onSelect={logOut}>
            <LogOutIcon />
            Log out
          </MenuItem>
        </MenuContent>
      </Menu>
    </div>
  );
}

function QueueCount() {
  const { data } = useQueue();
  if (!data?.length) return null;
  return <span className="tabular ml-auto text-mini text-fg-3">{data.length}</span>;
}

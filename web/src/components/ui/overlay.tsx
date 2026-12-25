"use client";

import { clsx } from "clsx";
import { Dialog as RadixDialog, DropdownMenu, Popover, Tooltip as RadixTooltip } from "radix-ui";
import { useEffect, useRef, useState, type ComponentProps, type KeyboardEvent, type ReactNode } from "react";

import { CheckIcon, CloseIcon } from "@/components/icons";
import { IconButton } from "./button";

const FLOATING =
  "z-50 rounded-xl bg-overlay shadow-pop outline-none data-[state=open]:animate-pop-in data-[state=closed]:animate-pop-out";

/** How long Windows waits for the second click of a double-click. */
const DOUBLE_CLICK_MS = 500;

interface DialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  title: string;
  /** Shown under the title; the title alone describes the dialog when this is missing. */
  description?: ReactNode;
  /** Hides the visible title bar and leaves the layout to the children. The title is still announced. */
  bare?: boolean;
  dismissable?: boolean;
  className?: string;
  children: ReactNode;
}

/** Radix returns focus to its own trigger only. These dialogs also open from shortcuts and list rows. */
function useReturnFocus(open: boolean) {
  const [wasOpen, setWasOpen] = useState(false);
  const [opener, setOpener] = useState<Element | null>(null);
  if (open !== wasOpen) {
    setWasOpen(open);
    if (open) setOpener(document.activeElement);
  }
  return (event: Event) => {
    event.preventDefault();
    // A command can close its menu by opening another dialog, which owns the focus from then on.
    if (document.querySelector("[role=dialog][data-state=open]")) return;
    if (opener instanceof HTMLElement) opener.focus({ preventScroll: true });
  };
}

/** State for a dialog about one thing. Each opening starts fresh, and the content stays while it fades out. */
export function useDialogFor<T>() {
  const [state, setState] = useState<{ subject: T | null; opening: number; open: boolean }>({
    subject: null,
    opening: 0,
    open: false,
  });
  return {
    subject: state.subject,
    /** Use as the dialog's key. */
    opening: state.opening,
    show: (subject: T) => setState((old) => ({ subject, opening: old.opening + 1, open: true })),
    props: { open: state.open, onOpenChange: (open: boolean) => setState((old) => ({ ...old, open })) },
  };
}

/** Ctrl or Cmd with Enter sends the dialog's form, also from a field where Enter alone starts a new line. */
function sendWithKeyboard(event: KeyboardEvent<HTMLElement>) {
  if (event.key !== "Enter" || event.defaultPrevented) return;
  const send = event.metaKey || event.ctrlKey;
  // Firefox would send the form a second time, and a held Enter would confirm the dialog it has just opened.
  if (send || event.repeat) event.preventDefault();
  if (send && !event.repeat) event.currentTarget.querySelector<HTMLButtonElement>("button[type=submit]")?.click();
}

export function Dialog({
  open,
  onOpenChange,
  title,
  description,
  bare,
  dismissable = true,
  className = "max-w-[440px]",
  children,
}: DialogProps) {
  const returnFocus = useReturnFocus(open);
  const openedAt = useRef(0);
  useEffect(() => {
    if (open) openedAt.current = performance.now();
  }, [open]);
  const keepOpen = (event: Event) => {
    if (!dismissable) event.preventDefault();
  };
  const closeFromOutside = (event: Event) => {
    // A double-click on the button that opens the dialog puts its second click out here.
    if (performance.now() - openedAt.current < DOUBLE_CLICK_MS) event.preventDefault();
    else keepOpen(event);
  };
  return (
    <RadixDialog.Root open={open} onOpenChange={onOpenChange}>
      <RadixDialog.Portal>
        <RadixDialog.Overlay
          // A press out here leaves the focus in the dialog.
          onMouseDown={(event) => event.target === event.currentTarget && event.preventDefault()}
          className="fixed inset-0 z-40 flex items-start justify-center overflow-y-auto bg-black/50 px-3 pt-[12vh] pb-6 data-[state=closed]:animate-fade-out data-[state=open]:animate-fade-in"
        >
          <RadixDialog.Content
            // The second click of a double-click must not land on a dialog that is fading out.
            inert={!open}
            onKeyDown={sendWithKeyboard}
            onEscapeKeyDown={keepOpen}
            onInteractOutside={closeFromOutside}
            onCloseAutoFocus={returnFocus}
            {...(description ? {} : { "aria-describedby": undefined })}
            className={clsx(FLOATING, "w-full", className)}
          >
            {bare ? (
              <RadixDialog.Title className="sr-only">{title}</RadixDialog.Title>
            ) : (
              <div className="flex items-start gap-3 px-5 pt-4">
                <div className="min-w-0 flex-1">
                  <RadixDialog.Title className="text-body">{title}</RadixDialog.Title>
                  {description && (
                    <RadixDialog.Description className="mt-1 text-fg-3">{description}</RadixDialog.Description>
                  )}
                </div>
                {dismissable && (
                  <RadixDialog.Close asChild>
                    <IconButton label="Close" className="-mr-1.5">
                      <CloseIcon />
                    </IconButton>
                  </RadixDialog.Close>
                )}
              </div>
            )}
            {children}
          </RadixDialog.Content>
        </RadixDialog.Overlay>
      </RadixDialog.Portal>
    </RadixDialog.Root>
  );
}

export function DialogFooter({ children }: { children: ReactNode }) {
  return <div className="flex items-center justify-end gap-2 border-t border-line px-4 py-3">{children}</div>;
}

/** A panel that slides in from the left: the sidebar on small screens. */
export function Drawer({ open, onOpenChange, title, children }: Omit<DialogProps, "description" | "bare" | "className">) {
  const returnFocus = useReturnFocus(open);
  return (
    <RadixDialog.Root open={open} onOpenChange={onOpenChange}>
      <RadixDialog.Portal>
        <RadixDialog.Overlay className="fixed inset-0 z-40 bg-black/50 data-[state=closed]:animate-fade-out data-[state=open]:animate-fade-in" />
        <RadixDialog.Content
          aria-describedby={undefined}
          // Focusing the first button instead would pop its tooltip.
          onOpenAutoFocus={(event) => {
            event.preventDefault();
            (event.currentTarget as HTMLElement).focus();
          }}
          onCloseAutoFocus={returnFocus}
          className="fixed inset-y-0 left-0 z-50 w-[272px] bg-canvas shadow-pop outline-none data-[state=closed]:animate-slide-out data-[state=open]:animate-slide-in"
        >
          <RadixDialog.Title className="sr-only">{title}</RadixDialog.Title>
          {children}
        </RadixDialog.Content>
      </RadixDialog.Portal>
    </RadixDialog.Root>
  );
}

export const Menu = DropdownMenu.Root;
export const MenuTrigger = DropdownMenu.Trigger;

export function MenuContent({ className, ...props }: ComponentProps<typeof DropdownMenu.Content>) {
  return (
    <DropdownMenu.Portal>
      <DropdownMenu.Content
        sideOffset={6}
        collisionPadding={8}
        {...props}
        className={clsx(FLOATING, "min-w-[200px] p-1", className)}
      />
    </DropdownMenu.Portal>
  );
}

const ITEM =
  "flex h-8 cursor-pointer items-center gap-2.5 rounded-lg px-2.5 text-ui text-fg-2 outline-none select-none data-[highlighted]:bg-active data-[highlighted]:text-fg data-[disabled]:opacity-45 [&_svg]:text-fg-3";

export function MenuItem({ className, ...props }: ComponentProps<typeof DropdownMenu.Item>) {
  return <DropdownMenu.Item {...props} className={clsx(ITEM, className)} />;
}

export function MenuCheckItem({ children, ...props }: ComponentProps<typeof DropdownMenu.CheckboxItem>) {
  return (
    <DropdownMenu.CheckboxItem {...props} className={ITEM}>
      {children}
      <DropdownMenu.ItemIndicator className="ml-auto">
        <CheckIcon />
      </DropdownMenu.ItemIndicator>
    </DropdownMenu.CheckboxItem>
  );
}

export function MenuLabel({ children }: { children: ReactNode }) {
  return <DropdownMenu.Label className="px-2.5 py-1.5 text-mini text-fg-3">{children}</DropdownMenu.Label>;
}

export const PopoverRoot = Popover.Root;
export const PopoverTrigger = Popover.Trigger;

export function PopoverContent({ className, ...props }: ComponentProps<typeof Popover.Content>) {
  return (
    <Popover.Portal>
      <Popover.Content align="start" sideOffset={6} collisionPadding={8} {...props} className={clsx(FLOATING, className)} />
    </Popover.Portal>
  );
}

export const TooltipProvider = RadixTooltip.Provider;

export function Tooltip({ label, keys, children }: { label: string; keys?: readonly string[]; children: ReactNode }) {
  return (
    <RadixTooltip.Root>
      <RadixTooltip.Trigger asChild>{children}</RadixTooltip.Trigger>
      <RadixTooltip.Portal>
        <RadixTooltip.Content
          sideOffset={6}
          collisionPadding={8}
          className="z-50 flex animate-fade-in items-center gap-2 rounded-lg bg-overlay px-2.5 py-1.5 text-mini text-fg-2 shadow-pop"
        >
          {label}
          {keys && <Keys keys={keys} />}
        </RadixTooltip.Content>
      </RadixTooltip.Portal>
    </RadixTooltip.Root>
  );
}

/** The Ctrl Enter hint inside a dialog's submit button. */
export function SendKeys() {
  return (
    <span className="max-sm:hidden [&_kbd]:border-current/30 [&_kbd]:text-current/80">
      <Keys keys={["Ctrl", "↵"]} />
    </span>
  );
}

export function Keys({ keys }: { keys: readonly string[] }) {
  return (
    <span className="flex gap-1" aria-hidden="true">
      {keys.map((key) => (
        <kbd
          key={key}
          className="inline-flex h-[18px] min-w-[18px] items-center justify-center rounded-[5px] border border-line-strong px-1 font-sans text-micro text-fg-3"
        >
          {key}
        </kbd>
      ))}
    </span>
  );
}

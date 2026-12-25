import { clsx } from "clsx";
import type { ComponentProps } from "react";

import { SpinnerIcon } from "@/components/icons";

const VARIANTS = {
  primary: "bg-accent text-white hover:bg-accent-hover shadow-[0_0.5px_1px_1px_rgb(0_0_0/0.3)]",
  secondary: "bg-control text-fg-2 hover:bg-control-hover hover:text-fg border border-line",
  ghost: "text-fg-3 hover:bg-active hover:text-fg",
  danger: "bg-red/15 text-red hover:bg-red/25",
} as const;

const SIZES = {
  sm: "h-7 px-2.5 gap-1.5 text-mini",
  md: "h-8 px-3 gap-1.5 text-ui",
  lg: "h-11 px-4 gap-2 text-ui",
} as const;

export interface ButtonProps extends ComponentProps<"button"> {
  variant?: keyof typeof VARIANTS;
  size?: keyof typeof SIZES;
  busy?: boolean;
}

export function Button({ variant = "secondary", size = "md", busy = false, className, children, ...props }: ButtonProps) {
  return (
    <button
      type="button"
      {...props}
      disabled={props.disabled || busy}
      aria-busy={busy || undefined}
      className={clsx(
        "inline-flex shrink-0 items-center justify-center rounded-full font-medium whitespace-nowrap select-none",
        "transition-[background-color,color,opacity,transform] duration-100 active:scale-[0.97] disabled:pointer-events-none disabled:opacity-50",
        VARIANTS[variant],
        SIZES[size],
        className,
      )}
    >
      {busy && <SpinnerIcon className="animate-spin-slow" />}
      {children}
    </button>
  );
}

export function IconButton({ label, className, ...props }: ComponentProps<"button"> & { label: string }) {
  return (
    <button
      type="button"
      aria-label={label}
      {...props}
      className={clsx(
        "inline-flex size-7 shrink-0 items-center justify-center rounded-full text-fg-3",
        "transition-[background-color,color,transform] duration-100 hover:bg-active hover:text-fg active:scale-95 disabled:pointer-events-none disabled:opacity-40",
        className,
      )}
    />
  );
}

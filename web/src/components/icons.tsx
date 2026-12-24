import type { SVGProps } from "react";

/** One 16px grid, one 1.5px line, round ends. */
function icon(paths: React.ReactNode) {
  return function Icon(props: SVGProps<SVGSVGElement>) {
    return (
      <svg
        width="16"
        height="16"
        viewBox="0 0 16 16"
        fill="none"
        stroke="currentColor"
        strokeWidth="1.5"
        strokeLinecap="round"
        strokeLinejoin="round"
        aria-hidden="true"
        {...props}
        className={`shrink-0 ${props.className ?? ""}`}
      >
        {paths}
      </svg>
    );
  };
}

export const OrdersIcon = icon(
  <>
    <path d="M6.5 4h7M6.5 8h7M6.5 12h7" />
    <path d="M2.5 4h.01M2.5 8h.01M2.5 12h.01" strokeWidth="2" />
  </>,
);
export const QueueIcon = icon(
  <>
    <path d="M2 9.5 3.6 4a1.5 1.5 0 0 1 1.45-1.1h5.9A1.5 1.5 0 0 1 12.4 4L14 9.5v2.2a1.5 1.5 0 0 1-1.5 1.5h-9A1.5 1.5 0 0 1 2 11.7Z" />
    <path d="M2 9.5h3.2l.9 1.6h3.8l.9-1.6H14" />
  </>,
);
export const PillIcon = icon(
  <g transform="rotate(-45 8 8)">
    <rect x="1.6" y="4.9" width="12.8" height="6.2" rx="3.1" />
    <path d="M8 4.9v6.2" />
  </g>,
);
export const RobotIcon = icon(
  <>
    <rect x="2.5" y="5.2" width="11" height="6.6" rx="2" />
    <path d="M8 5.2V2.8M4.8 14h.01M11.2 14h.01" />
    <path d="M6 8.5h.01M10 8.5h.01" strokeWidth="1.9" />
  </>,
);
export const ChainIcon = icon(
  <>
    <path d="M6.7 9.3a2.6 2.6 0 0 0 3.7 0l2.2-2.2a2.6 2.6 0 0 0-3.7-3.7l-.9.9" />
    <path d="M9.3 6.7a2.6 2.6 0 0 0-3.7 0L3.4 8.9a2.6 2.6 0 0 0 3.7 3.7l.9-.9" />
  </>,
);
export const MembersIcon = icon(
  <>
    <circle cx="6" cy="5.4" r="2.4" />
    <path d="M1.8 13c.3-2.2 2-3.6 4.2-3.6s3.9 1.4 4.2 3.6" />
    <path d="M10.7 3.2a2.3 2.3 0 0 1 0 4.3M12.3 9.9c1.1.5 1.8 1.5 2 2.9" />
  </>,
);
export const SearchIcon = icon(
  <>
    <circle cx="7" cy="7" r="4.3" />
    <path d="m10.2 10.2 3.3 3.3" />
  </>,
);
export const PlusIcon = icon(<path d="M8 3.2v9.6M3.2 8h9.6" />);
export const CheckIcon = icon(<path d="m3.2 8.4 3.1 3.1 6.5-7" />);
export const CloseIcon = icon(<path d="m4 4 8 8M12 4l-8 8" />);
export const ChevronDownIcon = icon(<path d="m4.5 6.3 3.5 3.5 3.5-3.5" />);
export const ChevronRightIcon = icon(<path d="m6.3 4.5 3.5 3.5-3.5 3.5" />);
export const ArrowRightIcon = icon(<path d="M3 8h10M9 4l4 4-4 4" />);
export const CopyIcon = icon(
  <>
    <rect x="5.5" y="5.5" width="8" height="8" rx="1.8" />
    <path d="M10.5 3.3A1.5 1.5 0 0 0 9.2 2.5H4A1.5 1.5 0 0 0 2.5 4v5.2c0 .6.3 1 .8 1.3" />
  </>,
);
export const LogOutIcon = icon(
  <>
    <path d="M6.2 13.5H4A1.5 1.5 0 0 1 2.5 12V4A1.5 1.5 0 0 1 4 2.5h2.2" />
    <path d="M10.5 11 13.5 8l-3-3M13.2 8H6.5" />
  </>,
);
export const WardIcon = icon(
  <>
    <path d="M8 14s4.5-3.9 4.5-7.4a4.5 4.5 0 0 0-9 0C3.5 10.1 8 14 8 14Z" />
    <circle cx="8" cy="6.6" r="1.5" />
  </>,
);
export const PatientIcon = icon(
  <>
    <circle cx="8" cy="5.2" r="2.6" />
    <path d="M3.2 13.3c.4-2.5 2.3-4 4.8-4s4.4 1.5 4.8 4" />
  </>,
);
export const AlertIcon = icon(
  <>
    <path d="M7 2.9 1.9 11.6a1.2 1.2 0 0 0 1 1.8h10.2a1.2 1.2 0 0 0 1-1.8L9 2.9a1.2 1.2 0 0 0-2 0Z" />
    <path d="M8 6.3v2.8M8 11.3h.01" />
  </>,
);
export const FilterIcon = icon(<path d="M2.5 4.5h11M4.8 8h6.4M6.8 11.5h2.4" />);
export const MenuIcon = icon(<path d="M2.5 5h11M2.5 11h11" />);
export const ShieldIcon = icon(
  <>
    <path d="M8 1.9 3 3.8v3.9c0 3 2 5.3 5 6.4 3-1.1 5-3.4 5-6.4V3.8Z" />
    <path d="m5.8 7.9 1.6 1.6 2.9-3.1" />
  </>,
);
export const KeyIcon = icon(
  <>
    <circle cx="5.3" cy="10.7" r="2.8" />
    <path d="m7.3 8.7 5.7-5.7M10.6 5.4l1.9 1.9" />
  </>,
);
export const EditIcon = icon(<path d="M9.9 3.7 12.3 6.1M3 13l.7-3 7-7a1.2 1.2 0 0 1 1.7 0l.6.6a1.2 1.2 0 0 1 0 1.7l-7 7Z" />);
export const SpinnerIcon = icon(<path d="M8 2.5A5.5 5.5 0 1 1 2.5 8" />);

/** The DoseRunner mark: a capsule whose tail breaks into speed lines. */
export function Logo({ size = 20, animated = false }: { size?: number; animated?: boolean }) {
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" fill="currentColor" aria-hidden="true" className="shrink-0">
      <g transform="rotate(-45 12 12)">
        <path d="M12.6 6.4h4.8a5.6 5.6 0 0 1 0 11.2h-4.8Z" />
        {[
          { x: 4.5, y: 6.4, width: 6.3 },
          { x: 0.8, y: 10.8, width: 10 },
          { x: 4.5, y: 15.2, width: 6.3 },
        ].map((line, i) => (
          <rect
            key={line.y}
            {...line}
            height="2.4"
            rx="1.2"
            className={animated ? "animate-dash" : undefined}
            style={animated ? { animationDelay: `${180 + i * 90}ms`, transformOrigin: `${line.x + line.width}px 0` } : undefined}
          />
        ))}
      </g>
    </svg>
  );
}

const UNITS = [
  { limit: 3_600, size: 60, suffix: "m" },
  { limit: 86_400, size: 3_600, suffix: "h" },
  { limit: Infinity, size: 86_400, suffix: "d" },
] as const;

export function shortId(id: string): string {
  return /^[0-9a-f]{8}-/i.test(id) ? id.slice(0, 8) : id;
}

export function ago(iso: string, now: number): string {
  const seconds = Math.max(0, Math.round((now - Date.parse(iso)) / 1000));
  if (seconds < 60) return "now";
  const unit = UNITS.find((u) => seconds < u.limit)!;
  return `${Math.floor(seconds / unit.size)}${unit.suffix}`;
}

const dateTime = new Intl.DateTimeFormat("en-GB", { day: "numeric", month: "short", hour: "2-digit", minute: "2-digit" });
const dateTimeSeconds = new Intl.DateTimeFormat("en-GB", {
  day: "numeric",
  month: "short",
  year: "numeric",
  hour: "2-digit",
  minute: "2-digit",
  second: "2-digit",
});

export const formatTime = (iso: string) => dateTime.format(new Date(iso));
export const formatExactTime = (iso: string) => dateTimeSeconds.format(new Date(iso));

export function formatSeconds(seconds: number): string {
  return seconds < 90 ? `${seconds} s` : `${Math.round(seconds / 60)} min`;
}

export function formLabel(form: string): string {
  return form.charAt(0) + form.slice(1).toLowerCase();
}

/** Where each REST prefix lives. Server only. */

interface Service {
  prefixes: readonly string[];
  env: string;
  local: string;
}

const SERVICES: readonly Service[] = [
  { prefixes: ["auth", "admin"], env: "IDENTITY_URL", local: "http://localhost:8081" },
  { prefixes: ["orders", "pharmacy", "formulary"], env: "ORDER_URL", local: "http://localhost:8082" },
  { prefixes: ["fleet"], env: "DISPATCH_URL", local: "http://localhost:8083" },
  { prefixes: ["custody"], env: "CUSTODY_URL", local: "http://localhost:8084" },
];

export type Env = Readonly<Record<string, string | undefined>>;

/**
 * The backend URL for a decoded path, or null when the path is not part of the public API. Segments are encoded again,
 * so nothing in a path can climb out of its prefix.
 */
export function backendUrl(segments: readonly string[], search = "", env: Env = process.env): URL | null {
  if (segments.length === 0 || segments.some((s) => s === "" || s === "." || s === "..")) return null;
  const service = SERVICES.find((s) => s.prefixes.includes(segments[0]!));
  if (!service) return null;
  const base = env.DOSERUNNER_GATEWAY_URL || env[service.env] || service.local;
  return new URL(`/${segments.map(encodeURIComponent).join("/")}${search}`, base);
}

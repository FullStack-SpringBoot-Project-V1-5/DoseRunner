import type { Role } from "./contract";

export type SectionId = "orders" | "pharmacy" | "formulary" | "fleet" | "audit" | "members";

export interface Section {
  id: SectionId;
  label: string;
  href: string;
  /** Second key of the "G then …" shortcut. */
  key: string;
  roles: readonly Role[];
}

/** Every page of the app and who may open it. Order matters: a user lands on their first section. */
export const SECTIONS: readonly Section[] = [
  { id: "pharmacy", label: "Pharmacy queue", href: "/app/pharmacy", key: "p", roles: ["PHARMACIST"] },
  { id: "orders", label: "Orders", href: "/app/orders", key: "o", roles: ["NURSE", "PHARMACIST"] },
  { id: "formulary", label: "Formulary", href: "/app/formulary", key: "d", roles: ["PHARMACIST"] },
  { id: "fleet", label: "Fleet", href: "/app/fleet", key: "f", roles: ["OPERATOR", "PHARMACIST"] },
  { id: "audit", label: "Custody audit", href: "/app/audit", key: "a", roles: ["AUDITOR"] },
  { id: "members", label: "Members", href: "/app/members", key: "m", roles: ["ADMIN"] },
];

export function sectionsFor(roles: readonly Role[]): Section[] {
  return SECTIONS.filter((section) => section.roles.some((role) => roles.includes(role)));
}

export function homeFor(roles: readonly Role[]): string {
  return sectionsFor(roles)[0]?.href ?? "/app/no-access";
}

/** Order pages are also open to auditors, who reach them from a custody record. */
export const ORDER_READERS: readonly Role[] = ["NURSE", "PHARMACIST", "AUDITOR"];

export const ROLE_LABEL: Record<Role, string> = {
  NURSE: "Nurse",
  PHARMACIST: "Pharmacist",
  OPERATOR: "Fleet operator",
  AUDITOR: "Auditor",
  ADMIN: "Admin",
};

"use client";

import { KeyIcon } from "@/components/icons";
import { EmptyState } from "@/components/ui/bits";
import { PageHeader } from "./page";

export function NoAccess() {
  return (
    <>
      <PageHeader icon={<KeyIcon />} title="No access yet" />
      <EmptyState icon={<KeyIcon />} title="Your account has no role">
        Ask a DoseRunner admin to give you one, then log in again.
      </EmptyState>
    </>
  );
}

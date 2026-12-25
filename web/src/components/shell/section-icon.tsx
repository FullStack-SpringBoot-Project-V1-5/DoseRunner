import { ChainIcon, MembersIcon, OrdersIcon, PillIcon, QueueIcon, RobotIcon } from "@/components/icons";
import type { SectionId } from "@/lib/access";

export const SECTION_ICON = {
  orders: OrdersIcon,
  pharmacy: QueueIcon,
  formulary: PillIcon,
  fleet: RobotIcon,
  audit: ChainIcon,
  members: MembersIcon,
} satisfies Record<SectionId, unknown>;

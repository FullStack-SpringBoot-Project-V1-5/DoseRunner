"use client";

import { useState, type FormEvent } from "react";
import { toast } from "sonner";

import { RobotIcon } from "@/components/icons";
import { Textarea } from "@/components/ui/bits";
import { Button } from "@/components/ui/button";
import { Dialog, DialogFooter, SendKeys } from "@/components/ui/overlay";
import { isConflict } from "@/lib/api";
import type { Order } from "@/lib/contract";
import { useConfirmDelivery, useConfirmPickup, useRejectOrder } from "@/lib/queries";

interface OrderDialogProps {
  order: Order;
  drugName: string;
  open: boolean;
  onOpenChange: (open: boolean) => void;
}

/** Nothing is left to confirm once someone else has moved the order. */
const closeOnConflict = (onOpenChange: (open: boolean) => void) => (error: Error) => {
  if (isConflict(error)) onOpenChange(false);
};

export function RejectDialog({ order, drugName, open, onOpenChange }: OrderDialogProps) {
  const reject = useRejectOrder();
  const [reason, setReason] = useState("");

  function submit(event: FormEvent) {
    event.preventDefault();
    reject.mutate(
      { id: order.id, reason: reason.trim() },
      {
        onSuccess: () => {
          onOpenChange(false);
          toast.success("Order rejected. The stock is available again.");
        },
        onError: closeOnConflict(onOpenChange),
      },
    );
  }

  return (
    <Dialog
      open={open}
      onOpenChange={onOpenChange}
      title="Reject this order?"
      description={`${drugName} × ${order.qty} for ${order.patientRef}. The nurse will see your reason.`}
    >
      <form onSubmit={submit}>
        <div className="px-5 py-4">
          <Textarea
            autoFocus
            aria-label="Reason"
            placeholder="Why can't this be dispensed?"
            value={reason}
            maxLength={512}
            onChange={(event) => setReason(event.target.value)}
          />
        </div>
        <DialogFooter>
          <Button variant="ghost" onClick={() => onOpenChange(false)}>
            Cancel
          </Button>
          <Button type="submit" variant="danger" busy={reject.isPending} disabled={!reason.trim()}>
            Reject order
            <SendKeys />
          </Button>
        </DialogFooter>
      </form>
    </Dialog>
  );
}

const HANDOVERS = {
  pickup: {
    title: (robot: string) => `Hand over to ${robot}`,
    check: "Load the medication and check the name on the robot. Confirming signs the pickup in the custody record.",
    button: "Confirm pickup",
    done: (robot: string) => `${robot} is on its way`,
  },
  deliver: {
    title: (robot: string) => `Receive from ${robot}`,
    check: "Take the medication and check the name on the robot. Confirming signs the delivery in the custody record.",
    button: "Confirm delivery",
    done: () => "Delivery signed",
  },
} as const;

export type Handover = keyof typeof HANDOVERS;

/** The two moments a medication changes hands. Both are signed and cannot be undone, so both ask once. */
export function HandoverDialog({ kind, order, drugName, open, onOpenChange }: OrderDialogProps & { kind: Handover }) {
  const pickup = useConfirmPickup();
  const deliver = useConfirmDelivery();
  const confirm = kind === "pickup" ? pickup : deliver;
  const copy = HANDOVERS[kind];
  const robotId = order.robotId ?? "";

  return (
    <Dialog open={open} onOpenChange={onOpenChange} title={copy.title(robotId)} description={copy.check}>
      <div className="px-5 py-4">
        <div className="flex items-center gap-3 rounded-lg border border-line bg-white/[0.02] px-4 py-3">
          <RobotIcon className="size-5 text-fg-2" />
          <div className="min-w-0">
            <p className="font-medium text-fg">{robotId}</p>
            <p className="text-fg-3">
              {drugName} × {order.qty}, {order.patientRef}
            </p>
          </div>
        </div>
      </div>
      <DialogFooter>
        <Button variant="ghost" onClick={() => onOpenChange(false)}>
          Cancel
        </Button>
        <Button
          variant="primary"
          autoFocus
          busy={confirm.isPending}
          onClick={() =>
            confirm.mutate(
              { id: order.id, robotId },
              {
                onSuccess: () => {
                  onOpenChange(false);
                  toast.success(copy.done(robotId));
                },
                onError: closeOnConflict(onOpenChange),
              },
            )
          }
        >
          {copy.button}
        </Button>
      </DialogFooter>
    </Dialog>
  );
}

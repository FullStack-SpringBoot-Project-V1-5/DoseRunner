"use client";

import { useQueryClient } from "@tanstack/react-query";
import { useState, type FormEvent } from "react";

import { Avatar, Input } from "@/components/ui/bits";
import { Button } from "@/components/ui/button";
import { Dialog } from "@/components/ui/overlay";
import { api, ApiError } from "@/lib/api";
import type { Me } from "@/lib/contract";
import { resumeSession, useSessionEnded } from "@/lib/session-state";

export async function logOut() {
  await api.delete("/session").catch(() => undefined);
  // A full page load drops every cached order, so the next person on this computer starts clean.
  // eslint-disable-next-line @next/next/no-location-assign-relative-destination
  window.location.assign("/login");
}

/** Asks for the password again when the token runs out, on top of whatever the person was doing. */
export function SessionDialog({ me }: { me: Me }) {
  const ended = useSessionEnded();
  const client = useQueryClient();
  const [busy, setBusy] = useState(false);
  const [problem, setProblem] = useState<string | null>(null);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const password = String(new FormData(event.currentTarget).get("password"));
    setBusy(true);
    setProblem(null);
    try {
      await api.post("/session", { username: me.username, password });
      resumeSession();
      await client.invalidateQueries();
    } catch (error) {
      setProblem(error instanceof ApiError ? error.message : "Something went wrong");
    } finally {
      setBusy(false);
    }
  }

  return (
    <Dialog open={ended} onOpenChange={() => undefined} dismissable={false} bare title="Session ended" className="max-w-[320px]">
      <form onSubmit={submit} className="flex flex-col items-center px-6 py-7 text-center">
        <Avatar name={me.username} size={40} />
        <p className="mt-4 text-body font-medium text-fg">Welcome back, {me.username}</p>
        <p className="mt-1 text-balance text-fg-3">Your session ended. Enter your password to carry on where you were.</p>
        <Input
          name="password"
          type="password"
          aria-label="Password"
          placeholder="Password"
          autoComplete="current-password"
          required
          autoFocus
          className="mt-5 text-center"
        />
        {problem && (
          <p role="alert" className="mt-2 text-red">
            {problem}
          </p>
        )}
        <Button type="submit" variant="primary" busy={busy} className="mt-3 h-9 w-full">
          Continue
        </Button>
        <Button variant="ghost" size="sm" className="mt-2" onClick={logOut}>
          Not you? Log out
        </Button>
      </form>
    </Dialog>
  );
}

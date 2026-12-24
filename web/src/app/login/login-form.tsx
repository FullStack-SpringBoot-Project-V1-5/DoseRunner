"use client";

import { AnimatePresence, motion } from "motion/react";
import { useRef, useState, type FormEvent } from "react";

import { ChainIcon, MembersIcon, PatientIcon, PillIcon, RobotIcon } from "@/components/icons";
import { Button } from "@/components/ui/button";
import { api, ApiError } from "@/lib/api";
import type { Me } from "@/lib/contract";

/** identity-service seeds one user per role in development (Flyway V2). */
const DEV_USERS = [
  { username: "nurse", label: "Continue as nurse", Icon: PatientIcon },
  { username: "pharmacist", label: "Continue as pharmacist", Icon: PillIcon },
  { username: "operator", label: "Continue as fleet operator", Icon: RobotIcon },
  { username: "auditor", label: "Continue as auditor", Icon: ChainIcon },
  { username: "admin", label: "Continue as admin", Icon: MembersIcon },
] as const;

const FIELD =
  "h-11 w-full rounded-full border border-line-strong bg-white/[0.03] px-4 text-center text-ui text-fg placeholder:text-fg-3 transition-colors duration-150 hover:border-white/15 focus-visible:border-accent focus-visible:outline-none";

export function LoginForm({ next, devPassword }: { next: string | null; devPassword: string | null }) {
  const [busy, setBusy] = useState<string | null>(null);
  const [problem, setProblem] = useState<string | null>(null);
  const password = useRef<HTMLInputElement>(null);

  async function logIn(source: string, credentials: { username: string; password: string }) {
    setBusy(source);
    setProblem(null);
    try {
      const { home } = await api.post<{ me: Me; home: string }>("/session", credentials);
      // A full load, so nothing cached for a previous user survives.
      window.location.assign(next ?? home);
    } catch (error) {
      setProblem(error instanceof ApiError ? error.message : "Something went wrong");
      setBusy(null);
      if (source === "form") password.current?.select();
    }
  }

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    void logIn("form", { username: String(form.get("username")), password: String(form.get("password")) });
  }

  return (
    <div className="mt-6 animate-rise [animation-delay:200ms]">
      <form onSubmit={submit} className="space-y-3">
        <input
          name="username"
          aria-label="Username"
          placeholder="Username"
          autoComplete="username"
          autoCapitalize="none"
          spellCheck={false}
          maxLength={64}
          required
          autoFocus
          className={FIELD}
        />
        <input
          ref={password}
          name="password"
          type="password"
          aria-label="Password"
          aria-describedby="login-problem"
          placeholder="Password"
          autoComplete="current-password"
          maxLength={72}
          required
          className={FIELD}
        />
        <Button type="submit" variant="primary" size="lg" className="w-full" busy={busy === "form"} disabled={busy !== null}>
          Continue
        </Button>
      </form>

      <div id="login-problem" role="alert">
        <AnimatePresence>
          {problem && (
            <motion.p
              initial={{ opacity: 0, height: 0 }}
              animate={{ opacity: 1, height: "auto" }}
              exit={{ opacity: 0, height: 0 }}
              transition={{ duration: 0.18 }}
              className="overflow-hidden text-center text-red"
            >
              <span className="block pt-3">{problem}</span>
            </motion.p>
          )}
        </AnimatePresence>
      </div>

      {devPassword && (
        <>
          <p className="mt-6 mb-3 flex items-center gap-3 text-mini text-fg-3 before:h-px before:flex-1 before:bg-line after:h-px after:flex-1 after:bg-line">
            Demo accounts
          </p>
          <div className="space-y-2">
            {DEV_USERS.map(({ username, label, Icon }) => (
              <Button
                key={username}
                className="h-10 w-full"
                busy={busy === username}
                disabled={busy !== null}
                onClick={() => logIn(username, { username, password: devPassword })}
              >
                {busy !== username && <Icon className="text-fg-3" />}
                {label}
              </Button>
            ))}
          </div>
        </>
      )}
    </div>
  );
}

import type { Metadata } from "next";
import { redirect } from "next/navigation";

import { Logo } from "@/components/icons";
import { homeFor } from "@/lib/access";
import { safeNext } from "@/lib/navigation";
import { getMe } from "@/lib/session";
import { LoginForm } from "./login-form";

export const metadata: Metadata = { title: "Log in" };

export default async function LoginPage({ searchParams }: PageProps<"/login">) {
  const { next } = await searchParams;
  const target = safeNext(typeof next === "string" ? next : null);
  // The page must still open when identity-service is down: the form then explains what is wrong.
  const me = await getMe().catch(() => null);
  if (me) redirect(target ?? homeFor(me.roles));

  return (
    <main className="relative grid min-h-dvh place-items-center overflow-hidden px-6 py-12">
      <div
        aria-hidden="true"
        className="absolute inset-0 animate-[fade-in_1.4s_var(--ease-out-quad)_both] bg-[radial-gradient(80%_55%_at_50%_-10%,rgb(94_106_210/0.13),transparent_70%),linear-gradient(#101213,var(--color-canvas)_45%)]"
      />
      <div className="relative w-full max-w-[288px]">
        <div className="flex justify-center text-fg">
          <Logo size={48} animated />
        </div>
        <h1 className="mt-8 animate-rise text-center text-[18px] leading-6 font-medium [animation-delay:120ms]">
          Log in to DoseRunner
        </h1>
        <LoginForm next={target} devPassword={process.env.DOSERUNNER_DEV_PASSWORD || null} />
        <p className="mt-8 animate-rise text-center text-balance text-fg-3 [animation-delay:320ms]">
          Need an account? Ask your DoseRunner admin.
        </p>
      </div>
    </main>
  );
}

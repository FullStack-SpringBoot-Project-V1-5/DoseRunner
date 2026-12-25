/** The page to open after login, when `?next=` names one inside the app. Anything else is ignored. */
export function safeNext(next: string | null | undefined): string | null {
  if (!next?.startsWith("/app/")) return null;
  const { origin, pathname, search } = new URL(next, "http://app.invalid");
  return origin === "http://app.invalid" && pathname.startsWith("/app/") ? pathname + search : null;
}

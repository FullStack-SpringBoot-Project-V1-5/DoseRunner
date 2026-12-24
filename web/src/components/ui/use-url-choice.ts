import { useSearchParams } from "next/navigation";

/** A choice kept in the address, so it is still there after opening something and going back. */
export function useUrlChoice<T extends string, F extends T | null>(name: string, choices: readonly T[], fallback: F) {
  const given = useSearchParams().get(name);
  const value: T | F = choices.find((choice) => choice === given) ?? fallback;
  const choose = (next: T | F) => {
    const url = new URL(window.location.href);
    if (next === null || next === fallback) url.searchParams.delete(name);
    else url.searchParams.set(name, next);
    window.history.replaceState(null, "", url);
  };
  return [value, choose] as const;
}

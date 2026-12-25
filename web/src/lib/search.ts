/**
 * Scores a search result: 0 hides it, and a word that starts with the search text ranks first.
 * The search library's own scorer accepts scattered letters, so "hep" would offer Mor-ph-in-e.
 * Two drugs must never be one keystroke apart by accident.
 */
export function matchText(text: string, search: string): number {
  const haystack = ` ${text.toLowerCase()}`;
  const words = search.toLowerCase().split(/\s+/).filter(Boolean);
  if (!words.every((word) => haystack.includes(word))) return 0;
  return words.every((word) => haystack.includes(` ${word}`)) ? 1 : 0.5;
}

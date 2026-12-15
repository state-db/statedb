import { clsx, type ClassValue } from "clsx";
import { twMerge } from "tailwind-merge";

export function cn(...inputs: ClassValue[]) {
  return twMerge(clsx(inputs));
}

function foldWords(text: string): string {
  return text.toLowerCase().replace(/[^\p{L}\p{N}]+/gu, " ").trim();
}

function shortUrnHash(urn: string): string {
  let hash = 0x811c9dc5;
  for (let i = 0; i < urn.length; i += 1) {
    hash ^= urn.charCodeAt(i);
    hash = Math.imul(hash, 0x01000193);
  }
  return (hash >>> 0).toString(16).padStart(8, "0");
}

// Appends a URN hash when two resources share folded name+type (different parents or punctuation-only differences).
export function resourceLabelMap(
  entries: ReadonlyArray<{ urn: string; name: string; type: string }>,
): Map<string, string> {
  const counts = new Map<string, number>();
  for (const entry of entries) {
    const key = foldWords(`${entry.name} ${entry.type}`);
    counts.set(key, (counts.get(key) ?? 0) + 1);
  }
  return new Map(
    entries.map((entry) => {
      const base = `${entry.name} (${entry.type})`;
      const key = foldWords(`${entry.name} ${entry.type}`);
      const label = (counts.get(key) ?? 0) > 1 ? `${base} [#${shortUrnHash(entry.urn)}]` : base;
      return [entry.urn, label];
    }),
  );
}

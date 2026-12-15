import { expect } from "bun:test";
import type { createAgent } from "@ui-sdk/react/agent";

type Agent = ReturnType<typeof createAgent>;
export type SnapshotEntry = ReturnType<Agent["snapshot"]>[number];

// Mirror @ui-sdk/core's word folding: lowercase, non-alphanumerics to spaces, whole-word containment.
function wordsOf(text: string): string {
  const folded = text
    .toLowerCase()
    .replace(/[^\p{L}\p{N}]+/gu, " ")
    .trim();
  return folded ? ` ${folded} ` : "";
}

export function activeSnapshotEntries(agent: Agent): SnapshotEntry[] {
  return agent
    .snapshot()
    .filter((entry) => !entry.offPage && entry.component !== "more" && entry.component !== "closed");
}

function itemLabel(item: unknown): string {
  if (typeof item === "string") return item;
  if (typeof item === "object" && item !== null && "label" in item) {
    const label = (item as { label?: unknown }).label;
    return typeof label === "string" ? label : "";
  }
  return "";
}

export function findLabelCollisions(entries: SnapshotEntry[]): string[] {
  const collisions: string[] = [];
  const indexed = entries.map((entry) => ({
    entry,
    labelWords: wordsOf(entry.label ?? ""),
  }));

  for (let i = 0; i < indexed.length; i += 1) {
    const left = indexed[i];
    if (!left.labelWords) {
      collisions.push(`"${left.entry.label ?? ""}" (${left.entry.component}) has no searchable words`);
      continue;
    }
    for (let j = i + 1; j < indexed.length; j += 1) {
      const right = indexed[j];
      if (!right.labelWords) continue;
      if (right.labelWords.includes(left.labelWords) || left.labelWords.includes(right.labelWords)) {
        collisions.push(
          `"${left.entry.label}" (${left.entry.component}) collides with "${right.entry.label}" (${right.entry.component})`,
        );
      }
    }

    const items: unknown = (left.entry as { items?: unknown }).items;
    if (Array.isArray(items)) {
      const itemLabels = (items as unknown[]).map(itemLabel);
      for (let a = 0; a < itemLabels.length; a += 1) {
        const leftItem = wordsOf(itemLabels[a]);
        if (!leftItem) {
          collisions.push(`Item #${a} inside "${left.entry.label}" (${left.entry.component}) has no searchable words`);
          continue;
        }
        for (let b = a + 1; b < itemLabels.length; b += 1) {
          const rightItem = wordsOf(itemLabels[b]);
          if (!rightItem) continue;
          if (leftItem.includes(rightItem) || rightItem.includes(leftItem)) {
            collisions.push(
              `"${itemLabels[a]}" collides with "${itemLabels[b]}" inside "${left.entry.label}" (${left.entry.component})`,
            );
          }
        }
      }
    }
  }

  return collisions;
}

export function assertNoLabelCollisions(agent: Agent): SnapshotEntry[] {
  const entries = activeSnapshotEntries(agent);
  for (const entry of entries) {
    expect(entry.label, `${entry.component} ${entry.ref} has no name`).toBeTruthy();
  }
  const collisions = findLabelCollisions(entries);
  expect(collisions, `Snapshot label collisions:\n${collisions.join("\n")}`).toEqual([]);
  return entries;
}
